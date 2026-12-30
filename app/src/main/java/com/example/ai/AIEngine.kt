package com.example.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.example.BuildConfig
import com.example.data.remote.AppCheckTokenDiagnostic
import com.example.data.remote.probeAppCheckTokenStatus
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private const val TAG = "FirebaseAIEngine"

interface AIEngine {
    val config: AiModelConfig

    fun isNetworkAvailable(): Boolean

    fun streamResponse(context: PreparedAiContext): Flow<AiStreamDelta>

    suspend fun generateText(
        systemInstruction: String,
        prompt: String,
        useUtilityModel: Boolean = false,
        maxOutputTokens: Int = 512
    ): String

    fun updateConfig(newConfig: AiModelConfig)
}

class FirebaseAIEngine(
    private val appContext: Context,
    initialConfig: AiModelConfig = AiModelConfig()
) : AIEngine {

    @Volatile
    private var _config: AiModelConfig = initialConfig

    override val config: AiModelConfig
        get() = _config

    override fun updateConfig(newConfig: AiModelConfig) {
        _config = newConfig
    }

    override fun isNetworkAvailable(): Boolean {
        return try {
            val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
            val network = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(network) ?: return false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (e: Exception) {
            Log.w(TAG, "Connectivity check failed; proceeding with network attempt", e)
            true
        }
    }

    private fun createModel(
        modelName: String,
        thinkingLevel: ThinkingLevel,
        systemInstruction: String?,
        maxOutputTokens: Int
    ): GenerativeModel {
        val safeThinking = sanitizeThinkingLevel(modelName, thinkingLevel)
        val sysContent: Content? = systemInstruction?.takeIf { it.isNotBlank() }?.let {
            content { text(it) }
        }
        return Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                this.maxOutputTokens = maxOutputTokens
                thinkingConfig = thinkingConfig {
                    this.thinkingLevel = safeThinking
                }
            },
            systemInstruction = sysContent
        )
    }

    private fun buildCurrentUserContent(ctx: PreparedAiContext): Content {
        return content("user") {
            ctx.mediaPayload.images.forEach { img ->
                image(img.bitmap)
            }
            ctx.mediaPayload.documents.forEach { doc ->
                inlineData(doc.bytes, doc.mimeType)
            }
            val combinedText = buildString {
                if (ctx.mediaPayload.textSnippets.isNotEmpty()) {
                    append(ctx.mediaPayload.textSnippets.joinToString("\n\n"))
                    append("\n\n")
                }
                if (ctx.mediaPayload.warnings.isNotEmpty()) {
                    append("[Attachment notes: ")
                    append(ctx.mediaPayload.warnings.joinToString("; "))
                    append("]\n\n")
                }
                when {
                    ctx.userPrompt.isNotBlank() -> append(ctx.userPrompt)
                    ctx.mediaPayload.images.isNotEmpty() -> append("Please analyze the attached image(s) carefully.")
                    ctx.mediaPayload.documents.isNotEmpty() -> append("Please summarize and analyze the attached document(s).")
                    ctx.mediaPayload.textSnippets.isNotEmpty() -> append("Please analyze the attached file(s).")
                }
            }
            text(combinedText)
        }
    }

    override fun streamResponse(context: PreparedAiContext): Flow<AiStreamDelta> = flow {
        if (!isNetworkAvailable()) {
            throw AiBrainException(
                type = AiErrorType.OFFLINE,
                message = "No internet connection. Please reconnect and try again."
            )
        }

        val currentConfig = _config
        val selectedModel = context.modelName.ifBlank { currentConfig.primaryModelName }
        val baseThinking = if (selectedModel == currentConfig.utilityModelName) {
            currentConfig.utilityThinkingLevel
        } else {
            context.thinkingLevelOverride ?: currentConfig.primaryThinkingLevel
        }

        val fullSystemInstruction = buildString {
            append(context.systemInstruction.trim())
            val directive = context.reasoningPlan?.toPromptDirective()
            if (!directive.isNullOrBlank()) {
                append("\n\n")
                append(directive)
            }
            if (!context.summaryContext.isNullOrBlank()) {
                append("\n\n[Earlier conversation summary]\n")
                append(context.summaryContext.trim())
            }
            if (!context.memoryContext.isNullOrBlank()) {
                append("\n\n[User-approved memory for ${context.mode.displayName}]\n")
                append(context.memoryContext.trim())
            }
        }

        val chatHistory = context.historyTurns.map { turn ->
            content(if (turn.isUser) "user" else "model") {
                text(turn.text)
            }
        }
        val userContent = buildCurrentUserContent(context)

        val candidates = buildList {
            val resolvedPrimaryThinking = sanitizeThinkingLevel(selectedModel, baseThinking)
            val hasMedia = context.mediaPayload.images.isNotEmpty() || context.mediaPayload.documents.isNotEmpty()
            val primaryTimeout = if (
                resolvedPrimaryThinking == ThinkingLevel.HIGH ||
                resolvedPrimaryThinking == ThinkingLevel.MEDIUM ||
                hasMedia
            ) {
                currentConfig.primaryTimeoutMs.coerceAtLeast(90_000L)
            } else {
                currentConfig.primaryTimeoutMs
            }
            add(
                ModelAttempt(
                    modelName = selectedModel,
                    thinkingLevel = resolvedPrimaryThinking,
                    timeoutMs = primaryTimeout,
                    isFallback = false
                )
            )
            if (currentConfig.allowFallbackOnTransientError && selectedModel != currentConfig.utilityModelName) {
                add(
                    ModelAttempt(
                        modelName = currentConfig.utilityModelName,
                        thinkingLevel = sanitizeThinkingLevel(
                            currentConfig.utilityModelName,
                            currentConfig.utilityThinkingLevel
                        ),
                        timeoutMs = currentConfig.fallbackTimeoutMs,
                        isFallback = true
                    )
                )
            }
        }

        var lastError: Throwable? = null
        for ((index, attempt) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val accumulated = StringBuilder()
            val startMs = System.currentTimeMillis()
            try {
                val model = createModel(
                    modelName = attempt.modelName,
                    thinkingLevel = attempt.thinkingLevel,
                    systemInstruction = fullSystemInstruction,
                    maxOutputTokens = context.maxOutputTokens
                )
                withTimeout(attempt.timeoutMs) {
                    val chat = model.startChat(history = chatHistory)
                    chat.sendMessageStream(userContent).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            accumulated.append(delta)
                            emit(
                                AiStreamDelta(
                                    deltaText = delta,
                                    accumulatedText = accumulated.toString(),
                                    modelName = attempt.modelName,
                                    usedFallback = attempt.isFallback
                                )
                            )
                        }
                    }
                }
                if (accumulated.isBlank()) {
                    throw AiBrainException(
                        type = AiErrorType.EMPTY_RESPONSE,
                        message = "The AI model (${attempt.modelName}) returned an empty response. Please try again."
                    )
                }
                return@flow
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    val elapsedMs = System.currentTimeMillis() - startMs
                    val canFallback = index < candidates.lastIndex && accumulated.isEmpty()
                    if (canFallback) {
                        Log.w(
                            TAG,
                            "Model ${attempt.modelName} (thinking=${attempt.thinkingLevel}) timed out after ${elapsedMs}ms before first token; failing over to ${candidates[index + 1].modelName}"
                        )
                        lastError = e
                        continue
                    }
                    Log.e(
                        TAG,
                        "Model ${attempt.modelName} (thinking=${attempt.thinkingLevel}) timed out after ${elapsedMs}ms (receivedChars=${accumulated.length})"
                    )
                    throw AiBrainException(
                        type = AiErrorType.TIMEOUT,
                        message = "Request to ${attempt.modelName} timed out after ${attempt.timeoutMs / 1000}s. Please check your connection and try again.",
                        cause = e
                    )
                }
                throw e
            } catch (e: AiBrainException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI streaming failed on model=${attempt.modelName} rootCause=${formatCauseChain(e)}", e)
                val canFallback = index < candidates.lastIndex &&
                    accumulated.isEmpty() &&
                    isTransientAiFailure(e)
                if (canFallback) {
                    Log.w(TAG, "Transient failure on ${attempt.modelName}; failing over to ${candidates[index + 1].modelName}")
                    lastError = e
                    continue
                }
                val mapped = mapException(e, attempt.modelName)
                if (mapped.type == AiErrorType.APP_CHECK_OR_AUTH) {
                    val diag = runAppCheckDiagnosticSafely()
                    throw mapException(e, attempt.modelName, diag)
                }
                throw mapped
            }
        }

        if (lastError != null) {
            throw mapException(lastError, selectedModel)
        }
    }

    override suspend fun generateText(
        systemInstruction: String,
        prompt: String,
        useUtilityModel: Boolean,
        maxOutputTokens: Int
    ): String {
        if (!isNetworkAvailable()) {
            throw AiBrainException(
                type = AiErrorType.OFFLINE,
                message = "No internet connection. Please reconnect and try again."
            )
        }
        val currentConfig = _config
        val modelName = if (useUtilityModel) currentConfig.utilityModelName else currentConfig.primaryModelName
        val thinkingLevel = sanitizeThinkingLevel(
            modelName,
            if (useUtilityModel) currentConfig.utilityThinkingLevel else currentConfig.primaryThinkingLevel
        )
        val timeoutMs = if (useUtilityModel) currentConfig.utilityTimeoutMs else currentConfig.primaryTimeoutMs

        val maxAttempts = 2
        for (attemptIndex in 0 until maxAttempts) {
            currentCoroutineContext().ensureActive()
            try {
                val model = createModel(
                    modelName = modelName,
                    thinkingLevel = thinkingLevel,
                    systemInstruction = systemInstruction,
                    maxOutputTokens = maxOutputTokens
                )
                val response = withTimeout(timeoutMs) {
                    model.generateContent(prompt)
                }
                return response.text?.trim().orEmpty().also {
                    if (it.isBlank()) {
                        throw AiBrainException(
                            type = AiErrorType.EMPTY_RESPONSE,
                            message = "Model ($modelName) returned an empty response."
                        )
                    }
                }
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    if (attemptIndex < maxAttempts - 1) {
                        Log.w(TAG, "generateText timed out on $modelName; retrying once")
                        delay(500L)
                        continue
                    }
                    throw AiBrainException(
                        type = AiErrorType.TIMEOUT,
                        message = "Request timed out while contacting $modelName.",
                        cause = e
                    )
                }
                throw e
            } catch (e: AiBrainException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "generateText failed on model=$modelName (attempt ${attemptIndex + 1}) rootCause=${formatCauseChain(e)}", e)
                if (attemptIndex < maxAttempts - 1 && isTransientAiFailure(e)) {
                    delay(600L)
                    continue
                }
                val mapped = mapException(e, modelName)
                if (mapped.type == AiErrorType.APP_CHECK_OR_AUTH) {
                    val diag = runAppCheckDiagnosticSafely()
                    throw mapException(e, modelName, diag)
                }
                throw mapped
            }
        }
        throw AiBrainException(
            type = AiErrorType.UNKNOWN,
            message = "AI generation failed on $modelName. Please try again."
        )
    }

    private suspend fun runAppCheckDiagnosticSafely(): AppCheckTokenDiagnostic? {
        return try {
            probeAppCheckTokenStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private data class ModelAttempt(
        val modelName: String,
        val thinkingLevel: ThinkingLevel,
        val timeoutMs: Long,
        val isFallback: Boolean
    )

    companion object {
        /**
         * Ensures the selected ThinkingLevel is supported by the target Gemini model.
         * gemini-4-hydrogen and gemini-3.8-flash reject ThinkingLevel.MINIMAL with HTTP 400.
         */
        fun sanitizeThinkingLevel(modelName: String, requested: ThinkingLevel): ThinkingLevel {
            val lower = modelName.lowercase()
            val forbidsMinimal = lower.contains("gemini-4-hydrogen") ||
                lower.contains("gemini-3.8-flash")
            return if (forbidsMinimal && requested == ThinkingLevel.MINIMAL) {
                ThinkingLevel.LOW
            } else {
                requested
            }
        }

        fun unwrapCauseChain(e: Throwable, maxDepth: Int = 6): List<Throwable> {
            val chain = mutableListOf<Throwable>()
            val seen = mutableSetOf<Throwable>()
            var current: Throwable? = e
            while (current != null && chain.size < maxDepth && seen.add(current)) {
                chain.add(current)
                current = current.cause
            }
            return chain
        }

        fun formatCauseChain(e: Throwable): String {
            return unwrapCauseChain(e).joinToString(" -> ") { cause ->
                val cleanMsg = cause.message
                    .orEmpty()
                    .replace(Regex("[A-Za-z0-9\\-_]{32,}"), "[redacted]")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(160)
                if (cleanMsg.isBlank()) cause::class.java.simpleName
                else "${cause::class.java.simpleName}: $cleanMsg"
            }
        }

        /**
         * Returns true ONLY for transient server/timeout/quota conditions that warrant
         * a bounded retry or fallback model. Unwraps FirebaseAI UnknownException wrappers
         * and never returns true for 400/401/403/404, App Check errors, permission issues,
         * or user cancellation.
         */
        fun isTransientAiFailure(e: Throwable): Boolean {
            val chain = unwrapCauseChain(e)
            if (chain.any { it is TimeoutCancellationException || it is RequestTimeoutException || it is SocketTimeoutException }) {
                return true
            }
            if (chain.any { it is CancellationException }) return false

            val combinedLower = chain.joinToString(" | ") { it.message.orEmpty() }.lowercase()
            val isNonRetryable = "app check" in combinedLower ||
                "attestation" in combinedLower ||
                "permission denied" in combinedLower ||
                "api not enabled" in combinedLower ||
                "service_disabled" in combinedLower ||
                "firebasevertexai" in combinedLower ||
                "400" in combinedLower ||
                "401" in combinedLower ||
                "403" in combinedLower ||
                "404" in combinedLower ||
                "invalid argument" in combinedLower ||
                "not supported" in combinedLower ||
                "unknown model" in combinedLower ||
                ("not found" in combinedLower && "model" in combinedLower)
            if (isNonRetryable) return false

            if (chain.any { it is QuotaExceededException || it is ServerException }) return true

            return "429" in combinedLower ||
                "503" in combinedLower ||
                "504" in combinedLower ||
                "deadline exceeded" in combinedLower ||
                "overloaded" in combinedLower ||
                "resource_exhausted" in combinedLower ||
                "resource exhausted" in combinedLower ||
                "temporarily unavailable" in combinedLower
        }

        fun mapException(
            e: Throwable,
            modelName: String,
            appCheckDiagnostic: AppCheckTokenDiagnostic? = null
        ): AiBrainException {
            if (e is AiBrainException) return e

            val chain = unwrapCauseChain(e)
            val rootCause = chain.lastOrNull() ?: e
            val combinedMsg = chain.mapNotNull { it.message?.takeIf(String::isNotBlank) }.joinToString(" | ")
            val lower = combinedMsg.lowercase()
            val cleanRootDetail = formatCauseChain(rootCause)
                .take(200)
                .ifBlank { e::class.java.simpleName }

            return when {
                chain.any { it is SocketTimeoutException || it is RequestTimeoutException || it is TimeoutCancellationException } ||
                    "deadline exceeded" in lower || "timed out" in lower -> {
                    AiBrainException(
                        type = AiErrorType.TIMEOUT,
                        message = "The request to $modelName timed out. Please try again.",
                        cause = e
                    )
                }
                chain.any { it is UnknownHostException || it is IOException } ||
                    "unable to resolve host" in lower || "unresolvedaddress" in lower ||
                    "failed to connect" in lower || "network is unreachable" in lower ||
                    "ssl" in lower || "connection reset" in lower || "connection abort" in lower -> {
                    AiBrainException(
                        type = AiErrorType.OFFLINE,
                        message = "Unable to reach the AI service ($cleanRootDetail). Please check your internet connection and retry.",
                        cause = e
                    )
                }
                chain.any { it is QuotaExceededException } || "429" in lower || "quota" in lower || "rate limit" in lower || "resource_exhausted" in lower || "resource exhausted" in lower -> {
                    AiBrainException(
                        type = AiErrorType.RATE_LIMITED,
                        message = "AI service rate limit or quota reached for $modelName. Please wait a moment and try again.",
                        cause = e
                    )
                }
                "app check" in lower || "403" in lower || "401" in lower || "permission denied" in lower || "api not enabled" in lower || "service_disabled" in lower || "attestation" in lower -> {
                    AiBrainException(
                        type = AiErrorType.APP_CHECK_OR_AUTH,
                        message = buildAuthDiagnosticMessage(rootCause, combinedMsg, lower, appCheckDiagnostic),
                        cause = e
                    )
                }
                "404" in lower || ("not found" in lower && "model" in lower) || "is not supported" in lower || "unknown model" in lower -> {
                    AiBrainException(
                        type = AiErrorType.MODEL_UNAVAILABLE,
                        message = "The configured model \"$modelName\" is unavailable or not supported on this Firebase project. No substitute model was used.",
                        cause = e
                    )
                }
                "413" in lower || "context length" in lower || "token limit" in lower || "too many tokens" in lower || "payload too large" in lower -> {
                    AiBrainException(
                        type = AiErrorType.CONTEXT_TOO_LONG,
                        message = "This conversation or attachment exceeds the model context limit. Start a new chat or attach a smaller file.",
                        cause = e
                    )
                }
                chain.any { it is ServerException } || "503" in lower || "500" in lower || "504" in lower || "overloaded" in lower || "unavailable" in lower -> {
                    AiBrainException(
                        type = AiErrorType.SERVER_ERROR,
                        message = "The AI service ($modelName) is temporarily unavailable. Please try again shortly.",
                        cause = e
                    )
                }
                else -> {
                    val userDetail = if (rootCause !== e) {
                        "AI request failed on $modelName ($cleanRootDetail). Please try again."
                    } else {
                        combinedMsg.ifBlank { "AI generation failed on $modelName ($cleanRootDetail). Please try again." }
                    }
                    AiBrainException(
                        type = AiErrorType.UNKNOWN,
                        message = userDetail,
                        cause = e
                    )
                }
            }
        }

        private fun buildAuthDiagnosticMessage(
            e: Throwable,
            rawMessage: String,
            lowerMessage: String,
            diag: AppCheckTokenDiagnostic?
        ): String {
            val cleanCause = rawMessage
                .replace(Regex("[A-Za-z0-9\\-_]{32,}"), "[redacted]")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(180)
                .ifBlank { e::class.java.simpleName }

            val hint = when {
                "api not enabled" in lowerMessage || "service_disabled" in lowerMessage || "firebasevertexai" in lowerMessage ->
                    "Enable the Firebase AI Logic API in Firebase Console for this project."
                diag != null && !diag.isInitialized ->
                    "App Check failed to initialize (${diag.detail})."
                diag != null && !diag.tokenAcquired ->
                    if (BuildConfig.DEBUG) {
                        "Debug App Check token failed (${diag.detail}). Register this device's debug token in Firebase Console > App Check."
                    } else {
                        "reCAPTCHA App Check token failed (${diag.detail}). Verify recaptcha_site_key and reCAPTCHA Enterprise in Firebase Console > App Check."
                    }
                "app check" in lowerMessage || "attestation" in lowerMessage ->
                    if (BuildConfig.DEBUG) {
                        "Verify this device's App Check debug token is registered in Firebase Console."
                    } else {
                        "Verify reCAPTCHA Enterprise site key and App Check are configured in Firebase Console."
                    }
                else ->
                    "Verify Firebase AI Logic is enabled, google-services.json matches com.aistudio.chatlufash.kqvmnr, and App Check is configured."
            }

            return "Firebase AI Logic authorization / App Check failed. $hint Detail: $cleanCause"
        }
    }
}
