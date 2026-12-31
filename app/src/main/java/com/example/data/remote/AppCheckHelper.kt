package com.example.data.remote

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "AppCheckInit"
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"
private const val PROBE_CACHE_TTL_MS = 30_000L

private val providerInstalled = AtomicBoolean(false)
private val probeMutex = Mutex()

@Volatile
private var activeProviderName: String = "uninitialized"

@Volatile
private var initializationError: String? = null

@Volatile
private var lastProbeResult: AppCheckTokenDiagnostic? = null

@Volatile
private var lastProbeElapsedMs: Long = 0L

data class AppCheckTokenDiagnostic(
    val providerName: String,
    val isInitialized: Boolean,
    val tokenAcquired: Boolean,
    val detail: String
)

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        val appContext = context.applicationContext

        // 1. Ensure default FirebaseApp is initialized exactly once before any Firebase SDK call
        val firebaseApp = if (FirebaseApp.getApps(appContext).isEmpty()) {
            FirebaseApp.initializeApp(appContext)
        } else {
            FirebaseApp.getInstance()
        }

        if (firebaseApp == null) {
            initializationError = "FirebaseApp initialization returned null. Check app/google-services.json."
            Log.e(TAG, initializationError!!)
            return
        }

        if (BuildConfig.DEBUG) {
            // 2. Debug builds: read optional debug token from launch intent (never hardcoded)
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)
            if (!debugToken.isNullOrEmpty()) {
                val prefs = appContext.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX${firebaseApp.persistenceKey}",
                    Context.MODE_PRIVATE
                )
                // Synchronous commit() is required before DebugAppCheckProviderFactory reads the secret.
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                // Clear any cached failed probe so the new debug token can be tested cleanly.
                lastProbeResult = null
                lastProbeElapsedMs = 0L
                Log.d(TAG, "App Check debug secret loaded from launch intent.")
            } else {
                Log.w(
                    TAG,
                    "No $DEBUG_TOKEN_EXTRA intent extra provided. Ensure this device's Firebase App Check debug token is registered in Firebase Console."
                )
            }

            if (providerInstalled.compareAndSet(false, true)) {
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
                activeProviderName = "DebugAppCheckProviderFactory"
                initializationError = null
                Log.d(TAG, "Installed DebugAppCheckProviderFactory for project=${firebaseApp.options.projectId}")
            }
        } else {
            // 3. Release builds: safely look up recaptcha_site_key without throwing Resources.NotFoundException
            val resId = appContext.resources.getIdentifier(
                RECAPTCHA_SITE_KEY_RES,
                "string",
                appContext.packageName
            )
            if (resId != 0) {
                val siteKey = appContext.getString(resId)
                if (siteKey.isNotBlank()) {
                    if (providerInstalled.compareAndSet(false, true)) {
                        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                            RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                        )
                        activeProviderName = "RecaptchaAppCheckProviderFactory"
                        initializationError = null
                        Log.d(TAG, "Installed RecaptchaAppCheckProviderFactory for project=${firebaseApp.options.projectId}")
                    }
                } else {
                    initializationError = "recaptcha_site_key resource string is blank."
                    Log.e(TAG, initializationError!!)
                }
            } else {
                initializationError = "recaptcha_site_key string resource not found in package."
                Log.e(TAG, initializationError!!)
            }
        }
    } catch (e: Exception) {
        initializationError = "${e::class.java.simpleName}: ${sanitizeDiagnostic(e.message)}"
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}

/**
 * Probes App Check token acquisition strictly for diagnostics without logging or returning the raw token.
 * Coalesces concurrent calls and caches the recent result to avoid rate-limiting the App Check endpoint.
 */
suspend fun probeAppCheckTokenStatus(): AppCheckTokenDiagnostic {
    val initErr = initializationError
    if (initErr != null || !providerInstalled.get()) {
        return AppCheckTokenDiagnostic(
            providerName = activeProviderName,
            isInitialized = false,
            tokenAcquired = false,
            detail = initErr ?: "App Check provider was not installed."
        )
    }

    return probeMutex.withLock {
        val now = SystemClock.elapsedRealtime()
        val cached = lastProbeResult
        if (cached != null && now - lastProbeElapsedMs < PROBE_CACHE_TTL_MS) {
            return@withLock cached
        }

        val fresh = try {
            val result = FirebaseAppCheck.getInstance().getAppCheckToken(false).await()
            val hasToken = result.token.isNotBlank()
            AppCheckTokenDiagnostic(
                providerName = activeProviderName,
                isInitialized = true,
                tokenAcquired = hasToken,
                detail = if (hasToken) {
                    "App Check token acquired via $activeProviderName."
                } else {
                    "App Check returned an empty token via $activeProviderName."
                }
            )
        } catch (e: Exception) {
            val reason = "${e::class.java.simpleName}: ${sanitizeDiagnostic(e.message)}"
            Log.e(TAG, "App Check token probe failed ($activeProviderName): $reason")
            AppCheckTokenDiagnostic(
                providerName = activeProviderName,
                isInitialized = true,
                tokenAcquired = false,
                detail = reason
            )
        }

        lastProbeResult = fresh
        lastProbeElapsedMs = now
        fresh
    }
}

fun getAppCheckProviderName(): String = activeProviderName

private fun sanitizeDiagnostic(raw: String?): String {
    if (raw.isNullOrBlank()) return "No error detail returned."
    return raw
        .replace(Regex("[A-Za-z0-9\\-_]{32,}"), "[redacted]")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(220)
}
