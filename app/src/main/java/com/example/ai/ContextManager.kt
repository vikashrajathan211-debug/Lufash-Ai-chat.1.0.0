package com.example.ai

import com.example.data.model.AppSettings
import com.example.data.model.ChatMessage
import com.example.data.model.GfProfile
import com.example.data.model.MessageRole
import com.example.data.model.PromptTool

/**
 * Smart Context Manager responsible for building strictly isolated, token-budgeted
 * request contexts for both Normal Chat and GF Mode:
 *
 * 1. Identify active mode (NORMAL vs GF).
 * 2. Load the appropriate system instructions (NormalChatEngine or GFChatEngine).
 * 3. Retrieve and trim the current conversation window (preserving clean alternation).
 * 4. Retrieve mode-isolated permitted long-term memory + conversation summary.
 * 5. Ingest and validate attachments (images, PDFs, text/code files).
 * 6. Return a PreparedAiContext ready for StreamingResponseManager.
 */
class ContextManager(
    private val aiEngine: AIEngine,
    private val normalChatEngine: NormalChatEngine,
    private val gfChatEngine: GFChatEngine,
    private val memoryManager: MemoryManager,
    private val imageUnderstandingManager: ImageUnderstandingManager
) {
    suspend fun prepareContext(
        input: EngineContextInput,
        settings: AppSettings,
        activeTool: PromptTool?,
        memoryEnabled: Boolean,
        gfProfile: GfProfile? = null,
        gfAdultConfirmed: Boolean = false
    ): PreparedAiContext {
        val config = aiEngine.config

        // 1. Filter clean messages & apply sliding context window budget
        val cleanHistory = input.historyMessages.filter {
            !it.isStreaming && !it.isError && it.content.isNotBlank() && it.conversationId == input.conversationId
        }
        val windowedTurns = buildBudgetedTurns(
            messages = cleanHistory,
            maxMessages = config.maxRecentMessages,
            maxChars = config.maxHistoryChars
        )

        // 2. Run deterministic Brain 2.0 request-processing pipeline
        val analysis = ReasoningPipeline.analyze(
            mode = input.mode,
            prompt = input.userPrompt,
            historyMessages = cleanHistory,
            attachments = input.attachments,
            settings = settings,
            activeTool = activeTool,
            config = config,
            isContinuation = input.isContinuation
        )

        // 3. Load strictly separated system instructions for active mode
        val systemInstruction = when (input.mode) {
            AiMode.NORMAL -> normalChatEngine.buildSystemInstruction(
                settings = settings,
                activeTool = activeTool,
                isContinuation = input.isContinuation,
                analysis = analysis,
                adultConfirmed = gfAdultConfirmed
            )
            AiMode.GF -> {
                requireNotNull(gfProfile) { "GF Profile must be configured before starting GF Mode chat." }
                gfChatEngine.buildSystemInstruction(
                    gfProfile = gfProfile,
                    activeTool = activeTool,
                    adultConfirmed = gfAdultConfirmed,
                    isContinuation = input.isContinuation,
                    analysis = analysis
                )
            }
        }

        // 4. Retrieve mode-isolated summary & relevance-ranked approved long-term memory
        val summary = if (memoryEnabled && input.conversationId.isNotBlank() && cleanHistory.size >= 4) {
            memoryManager.getConversationSummary(
                conversationId = input.conversationId,
                mode = input.mode,
                ownerId = input.ownerId
            )?.summaryText
        } else {
            null
        }

        val memoryBlock = memoryManager.buildMemoryContextBlock(
            mode = input.mode,
            ownerId = input.ownerId,
            enabled = memoryEnabled,
            maxEntries = config.maxMemoryEntriesInContext,
            maxChars = config.maxMemoryCharsInContext,
            queryHint = input.userPrompt
        )

        // 5. Process multimodal attachments (images, PDFs, DOCX, text/code docs)
        val mediaPayload = imageUnderstandingManager.prepareMediaPayload(input.attachments)

        return PreparedAiContext(
            mode = input.mode,
            ownerId = input.ownerId,
            conversationId = input.conversationId,
            systemInstruction = systemInstruction,
            summaryContext = summary,
            memoryContext = memoryBlock,
            historyTurns = windowedTurns,
            userPrompt = input.userPrompt,
            attachments = input.attachments,
            mediaPayload = mediaPayload,
            modelName = config.primaryModelName,
            maxOutputTokens = analysis.recommendedMaxOutputTokens,
            isContinuation = input.isContinuation,
            reasoningPlan = analysis,
            thinkingLevelOverride = analysis.thinkingLevel
        )
    }

    private fun buildBudgetedTurns(
        messages: List<ChatMessage>,
        maxMessages: Int,
        maxChars: Int
    ): List<AiConversationTurn> {
        val recent = messages.takeLast(maxMessages)
        val selectedReversed = mutableListOf<AiConversationTurn>()
        var charTotal = 0

        for (msg in recent.asReversed()) {
            val len = msg.content.length
            if (selectedReversed.isNotEmpty() && charTotal + len > maxChars) break
            val clipped = if (len > maxChars) msg.content.takeLast(maxChars) else msg.content
            selectedReversed.add(
                AiConversationTurn(
                    isUser = msg.role == MessageRole.USER,
                    text = clipped
                )
            )
            charTotal += clipped.length
        }

        // Merge consecutive same-role turns so Gemini startChat(history) always receives strict alternation
        val merged = mutableListOf<AiConversationTurn>()
        for (turn in selectedReversed.asReversed()) {
            val prev = merged.lastOrNull()
            if (prev != null && prev.isUser == turn.isUser) {
                merged[merged.lastIndex] = prev.copy(text = "${prev.text}\n\n${turn.text}".takeLast(maxChars))
            } else {
                merged.add(turn)
            }
        }
        // History must start with a user turn and end with a model turn (sendMessageStream appends the new user turn)
        while (merged.isNotEmpty() && !merged.first().isUser) {
            merged.removeAt(0)
        }
        while (merged.isNotEmpty() && merged.last().isUser) {
            merged.removeAt(merged.lastIndex)
        }
        return merged
    }
}
