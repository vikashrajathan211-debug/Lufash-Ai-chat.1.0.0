# CHAT LUFASH — AI Logic Diagnostic Report

**Generated:** 2026-12-31  
**Project Root:** CHAT LUFASH Android App (`com.aistudio.chatlufash.kqvmnr`, namespace `com.example`)  
**Firebase Project ID (from `app/google-services.json`):** `gen-lang-client-0240932532`  
**Firestore Database ID:** `ai-studio-android-chatlufa-1dea1800-d3f8-445e-9d9c-7b75c0dff1b4`  
**Report Purpose:** Complete inspection of the real AI Logic, Firebase AI Logic, App Check, Auth, streaming, voice, and backend configuration to diagnose AI request failures.

> **Read-only guarantee:** No existing project source files were modified, deleted, rewritten, or replaced during this collection. Only `AI_LOGIC_DIAGNOSTIC_REPORT.md` and `CHAT_LUFASH_AI_LOGIC_DIAGNOSTIC.zip` were created.  
> **Security guarantee:** Sensitive values (`api_key`, `oauth_client[].client_id`, `recaptcha_site_key`) were redacted in the copies placed inside the ZIP archive. No keystore files, private keys, passwords, tokens, or `.env` files are included.

---

## 1. Executive Summary of Root-Cause Findings

Based on direct inspection of the actual codebase and environment configuration, here are the most likely reasons CHAT LUFASH can fail to process AI requests (ranked by severity):

| Severity | Finding | Evidence | Impact |
| :--- | :--- | :--- | :--- |
| **CRITICAL** | **Debug signing SHA-1 mismatch between `debug.keystore` and `app/google-services.json`** | Container `debug.keystore` SHA-1 is `ED:F5:59:8D:A0:EF:0F:D0:F7:C5:9C:23:B0:4E:EF:21:EB:EC:2B:85`, whereas `app/google-services.json` registers `0daaf0717238b40daf51b28c5701b129934a836b`. | Google Sign-In (`CredentialManager`) and Firebase Auth/App Check bindings generated for the original repository's keystore do not match this environment's APK signature. |
| **CRITICAL** | **Firebase AI Logic & App Check backend provisioning / debug token risk** | In `DEBUG` builds, `AppCheckHelper.kt` installs `DebugAppCheckProviderFactory`. It relies on either a launch Intent extra `FIREBASE_APPCHECK_DEBUG_TOKEN` or a pre-registered device debug token in Firebase Console for `gen-lang-client-0240932532`. | If the app runs on a new emulator/device without the matching debug token registered (or if `"ai_logic"` was not provisioned for this environment), **every** `Firebase.ai` call (chat and Gemini TTS) fails with **HTTP 403 / App Check attestation error**. |
| **CRITICAL** | **Live Voice WebRTC backend unconfigured (`.env` missing, `VOICE_BACKEND_URL=""`)** | `.env` does not exist in workspace root; `.env.example` has empty values for all 9 variables; `BuildConfig.VOICE_BACKEND_URL` evaluates to `""`. | `VoiceRepository.isBackendConfigured()` returns `false`. Both OpenAI Realtime Live Voice (`POST /voice/session`) and Live Voice previews (`POST /voice/preview`) fail immediately as unconfigured. |
| **HIGH** | **Safety blocks & `ResponseStoppedException` not explicitly inspected** | Zero references to `ResponseStoppedException`, `blockReason`, or `finishReason` exist in `app/src/`. | If Gemini blocks a prompt (e.g., mature/romantic GF Mode or Normal Chat 18+ prompts) or truncates due to `maxOutputTokens`, `AIEngine.kt` reports a generic `"returned an empty response"` instead of the true cause. |
| **HIGH** | **`NET_CAPABILITY_VALIDATED` gate can trigger false `OFFLINE` failures** | `AIEngine.isNetworkAvailable()` requires both `NET_CAPABILITY_INTERNET` AND `NET_CAPABILITY_VALIDATED`. (`GeminiExpressiveVoiceEngine.isNetworkAvailable()` does *not* require `VALIDATED`.) | Emulators, VPNs, proxies, or captive networks can fail immediately with `AiErrorType.OFFLINE` ("No internet connection") even when HTTPS to Firebase succeeds. |
| **HIGH** | **Local quota consumed *before* AI request executes** | `StreamingResponseManager.executeStream()` calls `sessionManager.checkAndConsumeQuota(...)` at line 49 before `contextManager.prepareContext()` and `aiEngine.streamResponse()`. | Every failed attempt (403 App Check, offline, timeout, unsupported file) permanently consumes user hourly/daily quota (`30/hr, 120/day` guest; `60/hr, 300/day` registered). |
| **MEDIUM** | **Guest users cannot authenticate against `voice-session-server`** | `LiveVoiceViewModel.fetchFirebaseIdTokenOrNull()` returns `null` when signed out (Guest mode). `server.mjs` rejects missing credentials with HTTP `401`. | Even after deploying `backend/voice-session-server` with `FIREBASE_PROJECT_ID`, Guest users receive HTTP `401` unless signed in with Google or using `CHAT_LUFASH_AUTH_SECRET` (which the Android client does not send). |
| **MEDIUM** | **Excessive cumulative timeout budget & per-request model instantiation** | `AIEngine.kt` bumps `primaryTimeoutMs` to `>= 90_000L` for `HIGH`/`MEDIUM` thinking or media, plus `fallbackTimeoutMs = 45_000L` (up to **135s** total). `createModel()` also constructs a new `GenerativeModel` on every request instead of reusing lazy instances. | Requests can hang for 90–135 seconds before surfacing a timeout error. |
| **MEDIUM** | **Tight `maxOutputTokens = 48` on title generation** | `StreamingResponseManager.generateConversationTitle()` calls `generateText(..., useUtilityModel = true, maxOutputTokens = 48)`. | Because `maxOutputTokens` is shared with thinking tokens, even with `ThinkingLevel.MINIMAL` a `48`-token cap risks truncation/empty responses and falls back to naive prompt prefix titles. |
| **MEDIUM** | **Error details lost in `MainViewModel` and not persisted when `chatHistoryEnabled = true`** | `StreamEvent.Error` discards `errorType` and `cause` in `MainViewModel.kt`. `handleStreamFailure()` only adds an error bubble to `transientMessages` when `!saveHistory`; persistent chats only flash `uiState.errorMessage`. Also, `firestoreRepo.createConversation` / `saveMessage` `Result` values are not checked. | Hard to diagnose runtime failures from persisted chat state; Firestore permission/write failures during send are silent. |
| **MEDIUM** | **Unbounded combined attachment payload size** | `MainViewModel` allows up to 6 pending attachments; `ImageUnderstandingManager` permits PDFs up to `12 MB` each and does not check total combined inline bytes across images + PDFs. | Multiple large attachments can exceed Gemini's 20 MB inline media limit and trigger HTTP `413`. |
| **LOW** | **Substring matching in `AIEngine.isTransientAiFailure()`** | Checks `"400" in combinedLower`, `"401"`, `"403"`, `"404"`, and `"firebasevertexai"` as raw substrings. | Potential false-positive non-retryable classification if an unrelated error message contains those digits. |
| **LOW** | **Normal Chat 18+ prompt flag coupled to GF Mode toggle** | `ContextManager.kt` line 66 and `MainViewModel.kt` line 574 pass `gfAdultConfirmed` into `NormalChatEngine.buildSystemInstruction()`. | Enabling GF Mode 18+ confirmation also unlocks mature/sensual instruction text in Normal Chat, increasing likelihood of server-side Gemini safety blocks. |
| **FIXED (Prior Turn)** | **Empty `.env.example` vars broke `BuildConfig.java` generation** | Prior build failed at `:app:compileDebugJavaWithJavac` with `public static final String ALLOWED_ORIGINS = ;` (and `CHAT_LUFASH_AUTH_SECRET`, `OPENAI_API_KEY`). Fixed by adding the 8 server-only env vars to `secrets.ignoreList` in `app/build.gradle.kts`. | Verified fixed: `compile_applet` succeeds cleanly and server-only keys are no longer embedded into Android `BuildConfig`. |

---

## 2. AI Architecture Overview

CHAT LUFASH contains **three** distinct AI subsystems:

1. **Text & Multimodal Chat (Firebase AI Logic / Gemini)**
   - **SDK:** `com.google.firebase:firebase-ai` via Firebase BoM `35.1.0` (no `GEMINI_API_KEY` used; secured by Firebase App Check).
   - **Two strictly isolated chat modes:**
     - **Normal Chat** (`AiMode.NORMAL`, `NormalChatEngine`): Guest chats stored in Room (`chat_lufash_guest.db`); Google-signed-in chats stored in Firestore (`users/{uid}/conversations/{convId}/messages/{msgId}`).
     - **GF Mode** (`AiMode.GF`, `GFChatEngine`): Always stored locally in dedicated Room DB (`chat_lufash_gf.db`) with isolated memory (`chat_lufash_memory.db` keyed by `(mode, ownerId)`).
   - **Orchestration classes (`app/src/main/java/com/example/ai/`):**
     - `AiConfig.kt`: Central configuration (`AiModelConfig`), error taxonomy (`AiErrorType`), `StreamEvent` sealed interface, DTOs.
     - `ReasoningPipeline.kt`: Deterministic pre-flight analyzer (detects language/script: English/Hindi/Hinglish, intent, tone, complexity, strategy, `ThinkingLevel`, `maxOutputTokens`).
     - `ContextManager.kt`: Sliding window history builder (enforces strict user/model alternation & merges consecutive same-role turns), injects reasoning directive, summary, mode-isolated memory, and processes multimodal attachments via `ImageUnderstandingManager`.
     - `MemoryManager.kt`: Room DB (`chat_lufash_memory.db`) for user-approved memories & conversation summaries (uses `aiEngine.generateText(useUtilityModel = true)` to summarize older turns).
     - `ImageUnderstandingManager.kt`: Scales images (`maxImageDimension = 1280`, applies EXIF orientation), reads PDFs inline (`maxPdfBytes = 12 MB`), extracts DOCX XML text (`maxTextChars = 24_000`), and reads text/code files.
     - `UserSessionManager.kt`: Resolves owner IDs and enforces local hourly/daily rate limits persisted in DataStore (`chat_lufash_prefs`).
     - `StreamingResponseManager.kt`: Cold `Flow<StreamEvent>` runner wrapping offline check → local quota check → context prep → `aiEngine.streamResponse()`. Also runs `generateConversationTitle()`.
     - `AIEngine.kt` (`FirebaseAIEngine`): Actual `Firebase.ai.generativeModel(...)` execution, streaming, transient retry/failover, exception cause-chain unwrapping, and App Check diagnostic probing.
     - `ConversationRepository.kt`: Storage facade routing Normal Chat (Room or Firestore) vs GF Mode (Room).

2. **Expressive Cloud TTS (`app/src/main/java/com/example/voice/`)**
   - `GeminiExpressiveVoiceEngine.kt`: Calls `Firebase.ai.generativeModel(modelName = "gemini-3.1-flash-tts-preview")` with `@OptIn(PublicPreviewAPI::class)`, `ResponseModality.AUDIO`, and voice `"Kore"`. Streams PCM audio to Android `AudioTrack`. Also falls back to device Android `TextToSpeech` only when user toggles `useDeviceTts`.
   - `SpeechTextNormalizer.kt`: Cleans Markdown, normalizes dates/abbreviations, detects Hindi/Hinglish/English and emotion, chunks text (`maxChunkChars = 420`), builds TTS delivery prompt.
   - `VoiceController.kt`: Coordinates `SpeechRecognizer` (STT), `GeminiExpressiveVoiceEngine`, device `TextToSpeech`, and `AudioTrack` replay/pause/resume/stop.

3. **Realtime WebRTC Live Voice (OpenAI Realtime API + Node.js Backend)**
   - **Android (`app/src/main/java/com/example/voice/live/`):**
     - `VoiceRepository.kt`: Calls `POST {VOICE_BACKEND_URL}/voice/session` and `POST {VOICE_BACKEND_URL}/voice/preview`, then exchanges WebRTC SDP offer directly with `https://api.openai.com/v1/realtime/calls`.
     - `LiveVoiceManager.kt`: WebRTC (`io.getstream:stream-webrtc-android:1.3.10`) `PeerConnection`, `AudioTrack`, `oai-events` DataChannel, server VAD, interruption (`response.cancel` + `output_audio_buffer.clear`), reconnect logic (max 2 retries).
     - `RealtimeEventParser.kt`: Strict JSON event parser/builder for OpenAI Realtime events.
     - `LiveVoiceViewModel.kt`, `AudioDeviceManager.kt`, `VoicePermissionManager.kt`, `LiveVoiceModels.kt`.
   - **Backend (`backend/voice-session-server/`):**
     - Zero-dependency Node.js (`>=20`) HTTP server (`server.mjs`) exposing `GET /health`, `POST /voice/session`, and `POST /voice/preview`.
     - Verifies `CHAT_LUFASH_AUTH_SECRET` bearer token OR Firebase ID tokens (`RS256` verified via Google public certs against `FIREBASE_PROJECT_ID`).
     - Mints short-lived OpenAI Realtime ephemeral secrets (`POST https://api.openai.com/v1/realtime/client_secrets`) and TTS previews (`POST https://api.openai.com/v1/audio/speech`).
     - All 4 unit tests in `backend/voice-session-server/server.test.mjs` **pass** (`node --test`).

---

## 3. AI Request Execution Flow (Text & Multimodal Chat)

```
UI (ChatHomeScreen / GfChatScreen)
  └─> MainViewModel.sendMessage() / sendGfMessage()
        ├─> Persist new Conversation + User ChatMessage (Room or Firestore, if chatHistoryEnabled)
        ├─> [Parallel] StreamingResponseManager.generateConversationTitle(prompt)
        │     └─> FirebaseAIEngine.generateText(useUtilityModel=true, maxOutputTokens=48)
        │           └─> Firebase.ai.generativeModel("gemini-3.5-flash-lite").generateContent(...)
        └─> StreamingResponseManager.executeStream(input, settings, activeTool, memoryEnabled, isGuest, gfProfile, gfAdultConfirmed)
              ├─ 1. aiEngine.isNetworkAvailable()  [FAILS FAST if !NET_CAPABILITY_VALIDATED]
              ├─ 2. sessionManager.checkAndConsumeQuota()  [CONSUMES quota BEFORE API call]
              ├─ 3. contextManager.prepareContext()
              │     ├─ Clean & window history (maxRecentMessages=24, maxHistoryChars=28_000, strict user→model alternation)
              │     ├─ ReasoningPipeline.analyze() → intent, tone, complexity, strategy, thinkingLevel, maxOutputTokens
              │     ├─ NormalChatEngine / GFChatEngine.buildSystemInstruction()
              │     ├─ MemoryManager.getConversationSummary() + buildMemoryContextBlock()
              │     └─ ImageUnderstandingManager.prepareMediaPayload() [Bitmap<=1280px, PDF<=12MB, DOCX/text<=24k chars]
              ├─ 4. emit StreamEvent.Started(modelName, stageLabel)
              └─ 5. FirebaseAIEngine.streamResponse(prepared)
                    ├─ Build full systemInstruction (base + reasoning directive + summary + memory)
                    ├─ Build chatHistory + current user Content (images + inlineData PDFs + text)
                    ├─ Build candidates:
                    │    [0] primary: context.modelName ("gemini-4-hydrogen"), sanitized thinkingLevel, timeout 60s (90s if MEDIUM/HIGH/media)
                    │    [1] fallback: "gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, timeout 45s
                    ├─ For each candidate:
                    │    ├─ createModel() → Firebase.ai.generativeModel(...)
                    │    ├─ withTimeout(attempt.timeoutMs) { model.startChat(chatHistory).sendMessageStream(userContent).collect { ... } }
                    │    ├─ On empty accumulated text → AiBrainException(EMPTY_RESPONSE)
                    │    ├─ On TimeoutCancellationException before first token → failover to fallback
                    │    └─ On Exception:
                    │         ├─ If transient (429/503/504/QuotaExceeded/ServerException) & no tokens yet → failover
                    │         └─ Else mapException(); if APP_CHECK_OR_AUTH → probeAppCheckTokenStatus() and throw diagnostic message
                    └─ emit AiStreamDelta → StreamEvent.Delta → StreamEvent.Completed / StreamEvent.Error
```

---

## 4. Model Name & Configuration

| Role | Model ID | Default `ThinkingLevel` | Sanitization Rule | Timeout | Max Output Tokens |
| :--- | :--- | :--- | :--- | :--- | :--- |
| Primary Chat | `gemini-4-hydrogen` | `ThinkingLevel.LOW` (`MEDIUM` for EXPERT / DEEP_RESEARCH / MATH_AND_LOGIC) | `MINIMAL` forced to `LOW` (`gemini-4-hydrogen` & `gemini-3.8-flash` reject `MINIMAL` with HTTP 400) | `60s` (`90s` if `MEDIUM`/`HIGH` or media attached) | `4096` standard, `6144` complex, `8192` expert/code/research, `1536` concise |
| Fallback / Utility Chat | `gemini-3.5-flash-lite` | `ThinkingLevel.MINIMAL` | Allowed `MINIMAL` | `45s` (fallback), `30s` (utility) | `48` (title gen), `384` (summary), or task budget on failover |
| Expressive Cloud TTS | `gemini-3.1-flash-tts-preview` | Not set (audio modality) | `ResponseModality.AUDIO`, voice `"Kore"` | `25s` per chunk (max 2 attempts) | Default |
| Live Voice Realtime (Backend) | `gpt-realtime` (default) | N/A | Configured via `OPENAI_REALTIME_MODEL` | `12s` connect / `20s` read | Server-controlled |
| Live Voice Preview TTS (Backend) | `gpt-4o-mini-tts` (default) | N/A | Configured via `OPENAI_TTS_MODEL` | `12s` connect / `25s` read | Audio MP3 (max 4 MB) |
| Live Voice Transcription | `gpt-4o-mini-transcribe` | N/A | Set in `server.mjs` and `RealtimeEventParser.kt` | Realtime WebRTC | N/A |

---

## 5. Authentication Flow

1. **Google Sign-In (`app/src/main/java/com/example/auth/AuthHelper.kt`):**
   - Uses Jetpack `CredentialManager` + `GetSignInWithGoogleOption` (explicit tap) and `GetGoogleIdOption` (auto sign-in helper, defined in `AuthHelper.kt` though `MainActivity.kt` calls `onGoogleSignInClicked` and `signOutFromGoogle`).
   - Reads `R.string.default_web_client_id` (generated by `google-services` Gradle plugin from `app/google-services.json`'s `client_type: 3` OAuth client).
   - Signs into Firebase Auth via `Firebase.auth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()`.
   - **Mismatch detected:** `debug.keystore` SHA-1 (`ED:F5:59:8D:A0:EF:0F:D0:F7:C5:9C:23:B0:4E:EF:21:EB:EC:2B:85`) does **not** match `app/google-services.json` `certificate_hash` (`0daaf0717238b40daf51b28c5701b129934a836b`).
2. **Guest Mode (`UserSessionManager.kt` + `PreferencesManager.kt`):**
   - Does **not** use `signInAnonymously()`. Creates a local DataStore ID (`guest_<16 hex>`), storing chats locally in `chat_lufash_guest.db` and GF chats in `chat_lufash_gf.db`.
   - Note: Firebase AI Logic works for Guest users **only** if App Check attestation succeeds (it does not require Firebase Auth unless enforced).
   - Note: Firestore access is strictly gated by `request.auth != null && request.auth.uid == userId` (`firestore.rules`).
   - Note: OpenAI Live Voice backend returns HTTP `401` for Guest users if `FIREBASE_PROJECT_ID` is the only configured auth mechanism.

---

## 6. App Check & Firebase Initialization Configuration

- **Call site:** `MainActivity.onCreate()` line 40 calls `configureAppCheck(this, intent)` immediately after `super.onCreate(savedInstanceState)` and before `enableEdgeToEdge()`, `setContent`, and ViewModel creation.
- **No `Application` subclass** exists (follows Firebase AI Logic contract so `intent` can carry `FIREBASE_APPCHECK_DEBUG_TOKEN`).
- **Debug branch (`BuildConfig.DEBUG == true`):**
  1. Ensures `FirebaseApp` is initialized (`FirebaseApp.initializeApp(appContext)` if `FirebaseApp.getApps(appContext).isEmpty()`).
  2. Reads `intent?.getStringExtra("FIREBASE_APPCHECK_DEBUG_TOKEN")`.
  3. Writes it synchronously using `.commit()` to `SharedPreferences("com.google.firebase.appcheck.debug.store.<persistenceKey>")` under key `"com.google.firebase.appcheck.debug.DEBUG_SECRET"`.
  4. Installs `DebugAppCheckProviderFactory.getInstance()` once (`AtomicBoolean`).
- **Release branch (`BuildConfig.DEBUG == false`):**
  1. Dynamically looks up `recaptcha_site_key` string resource (present in `app/src/main/res/values/firebase_applet_config.xml`, redacted in ZIP).
  2. Installs `RecaptchaAppCheckProviderFactory.getInstance(siteKey)`.
- **Play Integrity:** Commented out in `app/build.gradle.kts` (`// implementation(libs.firebase.appcheck.playintegrity)`).
- **Diagnostic probe:** `probeAppCheckTokenStatus()` calls `FirebaseAppCheck.getInstance().getAppCheckToken(false).await()` and returns status without exposing the raw token.

---

## 7. API Access & Environment / Gradle Configuration

- **Firebase BoM:** `35.1.0`
- **Active Firebase & AI Dependencies (`app/build.gradle.kts` + `gradle/libs.versions.toml`):**
  - `firebase-ai`
  - `firebase-firestore`
  - `firebase-auth`
  - `firebase-appcheck-recaptcha`
  - `firebase-appcheck-debug`
  - `androidx-credentials` (`1.5.0`), `androidx-credentials-play-services` (`1.5.0`), `googleid` (`1.1.1`)
  - `stream-webrtc-android` (`1.3.10`)
  - `androidx-room-runtime` / `ktx` / `compiler` (`2.7.0`, KSP `2.3.14`)
  - `androidx-datastore-preferences` (`1.1.7`)
- **Build Toolchain:** AGP `9.1.1`, Gradle `9.3.1`, Kotlin `2.4.21`, `compileSdk = 37`, `targetSdk = 37`, `minSdk = 24`, Compose BOM `2026.06.01`.
- **Android Permissions (`AndroidManifest.xml`):** `INTERNET`, `ACCESS_NETWORK_STATE`, `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `BLUETOOTH_CONNECT`, `CAMERA`.
- **`.env` status:** Not present in workspace root (`env_exists=False`). `.env.example` contains 9 empty keys (all server-side except `VOICE_BACKEND_URL`).
- **`secrets` plugin (`app/build.gradle.kts`):** Ignores `FIREBASE_APPCHECK_DEBUG_TOKEN`, `VOICE_BACKEND_URL`, `ALLOWED_ORIGINS`, `CHAT_LUFASH_AUTH_SECRET`, `FIREBASE_PROJECT_ID`, `OPENAI_API_KEY`, `OPENAI_REALTIME_MODEL`, `OPENAI_TTS_MODEL`, `RATE_LIMIT_PER_MIN`, `SESSION_TTL_SECONDS`. `VOICE_BACKEND_URL` is exposed via explicit quoted `buildConfigField("String", "VOICE_BACKEND_URL", ...)`.

---

## 8. All Known AI Errors & Verified Diagnostics

### A. Build Error Observed & Resolved in Prior Turn
```text
> Task :app:compileDebugJavaWithJavac FAILED
/app/build/generated/source/buildConfig/debug/com/example/BuildConfig.java:12: error: illegal start of expression
  public static final String ALLOWED_ORIGINS = ;
                                               ^
/app/build/generated/source/buildConfig/debug/com/example/BuildConfig.java:13: error: illegal start of expression
  public static final String CHAT_LUFASH_AUTH_SECRET = ;
                                                       ^
/app/build/generated/source/buildConfig/debug/com/example/BuildConfig.java:15: error: illegal start of expression
  public static final String OPENAI_API_KEY = ;
                                              ^
3 errors
```
*Cause:* Secrets Gradle Plugin generated unquoted empty assignments for server-only `.env`/`.env.example` keys not listed in `ignoreList`.  
*Status:* Fixed in previous turn by adding those keys to `secrets.ignoreList`; `compile_applet` now succeeds.

### B. Certificate Fingerprint Mismatch (Observed Live Check)
```text
debug.keystore (current container):
  SHA1:   ED:F5:59:8D:A0:EF:0F:D0:F7:C5:9C:23:B0:4E:EF:21:EB:EC:2B:85
  SHA256: 04:35:DA:A2:EF:55:1F:67:07:AA:6D:6A:2E:9C:4E:B4:63:F2:67:45:FF:D4:2D:C6:9C:B0:80:90:B6:FE:37:2F

app/google-services.json (client[0].oauth_client[0].android_info.certificate_hash):
  SHA1:   0daaf0717238b40daf51b28c5701b129934a836b
```

### C. Backend Voice Server Unit Test Result (Observed Live Check)
`node --test backend/voice-session-server/server.test.mjs` → **4/4 passed** (389 ms).

### D. Runtime Errors / Logcat Stack Traces
**Not available in this environment.** There is no ADB / Android Emulator access from the agent container, so live runtime `FirebaseAIException` / HTTP 403 / App Check stack traces cannot be captured here.

### E. Error Types Mapped in Code (`AiErrorType`)
`OFFLINE`, `MODEL_UNAVAILABLE`, `APP_CHECK_OR_AUTH`, `RATE_LIMITED`, `LOCAL_QUOTA_EXCEEDED`, `TIMEOUT`, `CONTEXT_TOO_LONG`, `UNSUPPORTED_FILE`, `EMPTY_RESPONSE`, `SERVER_ERROR`, `UNKNOWN`.

---

## 9. Missing or Unconfigured Components

- `.env` file in project root — **Missing** (`VOICE_BACKEND_URL` is `""` at build time).
- Deployed `backend/voice-session-server` HTTPS URL — **Not configured**.
- Matching `app/google-services.json` / re-provisioned Firebase AI Logic & App Check registration for this container's `debug.keystore` SHA-1/SHA-256 — **Mismatch detected** (see Section 8B).
- Custom `Application` subclass — **Not present** (intentionally omitted per App Check contract).
- `ResponseStoppedException` / `finishReason` / `promptFeedback.blockReason` handling — **Missing** in `AIEngine.kt` and `GeminiExpressiveVoiceEngine.kt`.
- Device Logcat / runtime crash stack traces — **Unavailable** (no ADB/emulator access in container).
- `firebase-appcheck-playintegrity` — **Commented out** in `app/build.gradle.kts` (release uses `recaptcha`).
- `proguard-rules.pro` Firebase/WebRTC rules — **Not configured** (currently `isMinifyEnabled = false`, so not yet breaking).

---

## 10. Recommended Diagnostic Next Steps for External Developer

1. **Re-provision Firebase AI Logic & App Check** for `com.aistudio.chatlufash.kqvmnr` against the current `debug.keystore` SHA-1/SHA-256 (`ED:F5:59:...` / `04:35:DA:...`) and verify the device's App Check debug token is registered (or passed via `FIREBASE_APPCHECK_DEBUG_TOKEN` launch intent extra).
2. **Capture Logcat filtered on:** `FirebaseAIEngine`, `StreamingResponseMgr`, `AppCheckInit`, `GeminiVoiceEngine`, `FirestoreError`, `Auth`, `LiveVoiceManager` when sending a message.
3. **Inspect `finishReason` / `blockReason` and `ResponseStoppedException`** in `AIEngine.kt` to separate safety blocks from genuine empty responses.
4. **Verify `NET_CAPABILITY_VALIDATED`** isn't falsely triggering `OFFLINE` on the test device/emulator.
5. **Deploy `backend/voice-session-server`** if testing OpenAI Realtime Live Voice, set `VOICE_BACKEND_URL` in `.env` / Secrets, and rebuild.

---

## 11. Complete List of Files Collected in `CHAT_LUFASH_AI_LOGIC_DIAGNOSTIC.zip`

The archive preserves the exact relative folder structure from the repository root:

- `AI_LOGIC_DIAGNOSTIC_REPORT.md`
- `.env.example` *(all values empty)*
- `build.gradle.kts`
- `settings.gradle.kts`
- `gradle.properties`
- `gradle/libs.versions.toml`
- `metadata.json`
- `firebase.json`
- `firebase-blueprint.json`
- `firestore.rules`
- `app/build.gradle.kts`
- `app/proguard-rules.pro`
- `app/google-services.json` *(REDACTED: `api_key[].current_key`, `oauth_client[].client_id`)*
- `app/src/main/AndroidManifest.xml`
- `app/src/main/res/values/firebase_applet_config.xml` *(REDACTED: `recaptcha_site_key`)*
- `app/src/main/res/values/strings.xml`
- `app/src/main/res/xml/file_paths.xml`
- `app/src/main/java/com/example/MainActivity.kt`
- `app/src/main/java/com/example/ui/MainViewModel.kt`
- `app/src/main/java/com/example/ai/AIEngine.kt`
- `app/src/main/java/com/example/ai/AiConfig.kt`
- `app/src/main/java/com/example/ai/ContextManager.kt`
- `app/src/main/java/com/example/ai/ConversationRepository.kt`
- `app/src/main/java/com/example/ai/GFChatEngine.kt`
- `app/src/main/java/com/example/ai/ImageUnderstandingManager.kt`
- `app/src/main/java/com/example/ai/MemoryManager.kt`
- `app/src/main/java/com/example/ai/NormalChatEngine.kt`
- `app/src/main/java/com/example/ai/ReasoningPipeline.kt`
- `app/src/main/java/com/example/ai/StreamingResponseManager.kt`
- `app/src/main/java/com/example/ai/UserSessionManager.kt`
- `app/src/main/java/com/example/auth/AuthHelper.kt`
- `app/src/main/java/com/example/data/remote/AppCheckHelper.kt`
- `app/src/main/java/com/example/data/remote/FirestoreChatRepository.kt`
- `app/src/main/java/com/example/data/remote/FirestoreErrorHandler.kt`
- `app/src/main/java/com/example/data/model/ChatModels.kt`
- `app/src/main/java/com/example/data/local/ChatDao.kt`
- `app/src/main/java/com/example/data/local/ChatDatabase.kt`
- `app/src/main/java/com/example/data/local/ChatEntities.kt`
- `app/src/main/java/com/example/data/local/GfChatRepository.kt`
- `app/src/main/java/com/example/data/local/GuestChatRepository.kt`
- `app/src/main/java/com/example/data/local/PreferencesManager.kt`
- `app/src/main/java/com/example/voice/GeminiExpressiveVoiceEngine.kt`
- `app/src/main/java/com/example/voice/SpeechTextNormalizer.kt`
- `app/src/main/java/com/example/voice/VoiceController.kt`
- `app/src/main/java/com/example/voice/live/AudioDeviceManager.kt`
- `app/src/main/java/com/example/voice/live/LiveVoiceManager.kt`
- `app/src/main/java/com/example/voice/live/LiveVoiceModels.kt`
- `app/src/main/java/com/example/voice/live/LiveVoiceViewModel.kt`
- `app/src/main/java/com/example/voice/live/RealtimeEventParser.kt`
- `app/src/main/java/com/example/voice/live/VoicePermissionManager.kt`
- `app/src/main/java/com/example/voice/live/VoiceRepository.kt`
- `app/src/test/java/com/example/ai/AiBrainEngineTest.kt`
- `app/src/test/java/com/example/voice/live/LiveVoiceTest.kt`
- `backend/voice-session-server/Dockerfile`
- `backend/voice-session-server/README.md`
- `backend/voice-session-server/package.json`
- `backend/voice-session-server/server.mjs`
- `backend/voice-session-server/server.test.mjs`
