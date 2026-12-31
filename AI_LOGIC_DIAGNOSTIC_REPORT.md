# CHAT LUFASH — AI Logic Diagnostic Report

**Generated:** 2026-12-31  
**Project Root:** CHAT LUFASH Android App (`com.aistudio.chatlufash.kqvmnr`, namespace `com.example`)  
**Firestore Database ID (from `firebase_applet_config.xml`):** `ai-studio-android-chatlufa-1dea1800-d3f8-445e-9d9c-7b75c0dff1b4`  
**`app/google-services.json` Status:** **MISSING on disk** (not present in workspace root or `app/`)  
**Report Purpose:** Complete read-only inspection of the current real AI Logic, Firebase AI Logic, App Check, Auth, streaming, voice, and backend configuration to diagnose why CHAT LUFASH can fail to build or process AI requests.

> **Read-only guarantee:** No existing application source, Gradle, manifest, or configuration files were modified, deleted, rewritten, or replaced during this collection. Only `AI_LOGIC_DIAGNOSTIC_REPORT.md` and `CHAT_LUFASH_AI_LOGIC_DIAGNOSTIC.zip` were updated as requested.  
> **Security guarantee:** `recaptcha_site_key` in the archived copy of `app/src/main/res/values/firebase_applet_config.xml` is redacted. No keystore files (`debug.keystore`, `debug.keystore.base64`), private keys, passwords, access tokens, or `.env` files are included in the archive.

---

## 1. Executive Summary of Root-Cause Findings (Current Workspace State)

Based on direct inspection and live build/test verification of the **current** project files on disk:

| Severity | Finding | Evidence | Impact |
| :--- | :--- | :--- | :--- |
| **CRITICAL (BUILD BLOCKER)** | **`app/google-services.json` is missing from `app/`** | `os.path.exists("app/google-services.json") == False`. Live `compile_applet` (`:app:compileDebugKotlin`) **failed** with `Unresolved reference 'default_web_client_id'` at `AuthHelper.kt:52` and `AuthHelper.kt:98`. | The app **cannot currently compile** until a valid `app/google-services.json` for `com.aistudio.chatlufash.kqvmnr` is restored/provisioned (the `google-services` Gradle plugin generates `R.string.default_web_client_id` and Firebase options from it). |
| **CRITICAL** | **Firebase AI Logic & App Check provisioning / signing fingerprint alignment** | Current container `debug.keystore` SHA-1 is `FF:C6:15:4C:3A:16:E9:69:44:A3:07:26:BF:3D:A6:47:C0:24:F4:C9` and SHA-256 is `F3:C0:77:FC:DB:9D:46:2D:26:E4:36:06:8A:B5:71:04:F0:5D:CE:8E:94:BC:26:30:0B:85:F5:D6:02:42:4D:B4`. In `DEBUG` builds, `AppCheckHelper.kt` installs `DebugAppCheckProviderFactory` and relies on `FIREBASE_APPCHECK_DEBUG_TOKEN` launch intent extra (via `onCreate`/`onNewIntent`) or a registered debug token in Firebase Console. | Without matching Firebase registration (`google-services.json` + App Check debug token + enabled AI Logic API), Google Sign-In fails and **every** `Firebase.ai` call (chat and Gemini TTS) fails with **HTTP 403 / App Check attestation error**. |
| **CRITICAL** | **Live Voice WebRTC backend unconfigured (`VOICE_BACKEND_URL=""`)** | `.env.example` contains 9 empty keys (`ALLOWED_ORIGINS`, `CHAT_LUFASH_AUTH_SECRET`, `FIREBASE_PROJECT_ID`, `OPENAI_API_KEY`, `OPENAI_REALTIME_MODEL`, `OPENAI_TTS_MODEL`, `RATE_LIMIT_PER_MIN`, `SESSION_TTL_SECONDS`, `VOICE_BACKEND_URL`). No persistent populated `.env` file is present in the workspace. | `VoiceRepository.isBackendConfigured()` evaluates to `false`. OpenAI Realtime Live Voice (`POST /voice/session`) and voice previews (`POST /voice/preview`) are unavailable until deployed and configured. |
| **HIGH** | **Safety blocks & `ResponseStoppedException` not explicitly inspected** | Zero matches for `ResponseStoppedException`, `blockReason`, or `finishReason` in `app/src/main/`. | If Gemini blocks a prompt (safety filter) or truncates due to `maxOutputTokens`, `AIEngine.kt` reports a generic `"returned an empty response"` instead of the actual stop/block reason. |
| **HIGH** | **`NET_CAPABILITY_VALIDATED` gate can trigger false `OFFLINE` failures** | `AIEngine.kt:73` requires both `NET_CAPABILITY_INTERNET` AND `NET_CAPABILITY_VALIDATED` (unlike `GeminiExpressiveVoiceEngine.kt:63`, which checks only `NET_CAPABILITY_INTERNET`). | Emulators, VPNs, proxies, or captive networks can fail immediately with `AiErrorType.OFFLINE` even when HTTPS to Firebase succeeds. |
| **HIGH** | **Local quota consumed *before* AI request executes** | `StreamingResponseManager.kt:49` calls `sessionManager.checkAndConsumeQuota(isGuest = isGuest, config = aiEngine.config)` before `contextManager.prepareContext()` and `aiEngine.streamResponse()`. | Every failed request (403 App Check, timeout, unsupported file, empty response) permanently consumes hourly/daily quota (`30/hr, 120/day` guest; `60/hr, 300/day` registered). |
| **MEDIUM** | **Guest users cannot authenticate against `voice-session-server`** | `LiveVoiceViewModel.fetchFirebaseIdTokenOrNull()` returns `null` when signed out (Guest mode), while `server.mjs` rejects missing credentials with HTTP `401`. | Even with `backend/voice-session-server` deployed, Guest mode receives HTTP `401` unless signed in with Google. |
| **MEDIUM** | **Excessive cumulative timeout budget & per-request model instantiation** | `AIEngine.kt` sets `primaryTimeoutMs` to `>= 90_000L` for `MEDIUM`/`HIGH` thinking or attached media, plus `fallbackTimeoutMs = 45_000L` (up to **135s** total). `createModel()` constructs a fresh `GenerativeModel` per request. | Requests can hang up to 90–135 seconds before timing out. |
| **MEDIUM** | **Tight `maxOutputTokens = 48` on conversation title generation** | `StreamingResponseManager.kt:136` calls `generateText(..., useUtilityModel = true, maxOutputTokens = 48)`. | Because `maxOutputTokens` is shared with thinking tokens, even `ThinkingLevel.MINIMAL` risks truncation/empty responses and naive prefix fallbacks. |
| **MEDIUM** | **Error details lost in `MainViewModel` & unchecked Firestore write results** | `MainViewModel.kt` discards `errorType`/`cause` on `StreamEvent.Error` (lines 799, 991, 1073, 1186, 1901, 2058, 2134, 2229). `firestoreRepo.createConversation` and `firestoreRepo.saveMessage` `Result` return values at lines 724 and 734 are unchecked. | Harder to diagnose runtime errors from UI/state; Firestore write failures during send can fail silently. |
| **MEDIUM** | **No combined inline attachment size cap** | `ImageUnderstandingManager.kt` enforces `maxPdfBytes = 12 * 1024 * 1024` *per PDF* but does not enforce a total combined payload budget across multiple images + PDFs. | Multiple large attachments can exceed Gemini's 20 MB inline media limit and return HTTP `413`. |
| **LOW** | **Substring matching in `AIEngine.isTransientAiFailure()`** | Checks `"400"`, `"401"`, `"403"`, `"404"`, and `"firebasevertexai"` as raw substrings across exception messages (`AIEngine.kt:444-448`). | Can produce false-positive non-retryable classification if unrelated text contains those digits. |
| **LOW** | **Normal Chat 18+ prompt flag coupled to `gfAdultConfirmed`** | `ContextManager.kt:66` passes `gfAdultConfirmed` into `NormalChatEngine.buildSystemInstruction()`. | Confirming 18+ in GF Mode also alters Normal Chat instructions, increasing potential Gemini safety blocks. |

### Recent Improvements Observed on Disk (vs. Prior Snapshot)
- `MainActivity.kt` now overrides `onNewIntent(intent)` to re-invoke `configureAppCheck(this, intent)` when a new launch intent arrives carrying `FIREBASE_APPCHECK_DEBUG_TOKEN`.
- `AppCheckHelper.kt` now caches and coalesces `probeAppCheckTokenStatus()` calls using a `Mutex` and `PROBE_CACHE_TTL_MS = 30_000L` (cleared whenever a new debug token is loaded via intent) to avoid rate-limiting the App Check endpoint.
- `MainViewModel.kt` now triggers `streamingManager.generateConversationTitle(prompt)` **after** saving the assistant message instead of firing it in parallel with the primary stream, reducing concurrent App Check / Gemini requests on the first turn.
- `app/build.gradle.kts` already includes all 8 server-only `.env` keys plus `FIREBASE_APPCHECK_DEBUG_TOKEN` and `VOICE_BACKEND_URL` in `secrets.ignoreList`, exposing `VOICE_BACKEND_URL` as a quoted `buildConfigField`.

---

## 2. AI Architecture Overview

CHAT LUFASH contains **three** distinct AI subsystems:

1. **Text & Multimodal Chat (Firebase AI Logic / Gemini)**
   - **SDK:** `com.google.firebase:firebase-ai` via Firebase BoM `35.1.0` (secured via Firebase App Check; no `GEMINI_API_KEY` used).
   - **Two isolated chat modes:**
     - **Normal Chat** (`AiMode.NORMAL`, `NormalChatEngine`): Guest chats in Room (`chat_lufash_guest.db`); authenticated Google chats in Firestore (`users/{uid}/conversations/{convId}/messages/{msgId}`).
     - **GF Mode** (`AiMode.GF`, `GFChatEngine`): Always local in dedicated Room DB (`chat_lufash_gf.db`) with isolated memory (`chat_lufash_memory.db` keyed by `(mode, ownerId)`).
   - **Core orchestration (`app/src/main/java/com/example/ai/`):**
     - `AiConfig.kt`: `AiModelConfig`, `AiErrorType`, `AiBrainException`, `StreamEvent`, DTOs.
     - `ReasoningPipeline.kt`: Deterministic pre-flight analyzer (language/script detection, intent, tone, complexity, strategy, `ThinkingLevel`, `maxOutputTokens`).
     - `ContextManager.kt`: Windowed history builder (strict user/model alternation, consecutive turn merging), reasoning directive injection, summary/memory injection, multimodal prep via `ImageUnderstandingManager`.
     - `MemoryManager.kt`: Room DB (`chat_lufash_memory.db`) for approved memories and conversation summaries (uses `aiEngine.generateText(useUtilityModel = true)`).
     - `ImageUnderstandingManager.kt`: EXIF-aware bitmap scaling (`maxImageDimension = 1280`), PDF inline bytes (`maxPdfBytes = 12 MB`), DOCX XML extraction & text/code files (`maxTextChars = 24_000`).
     - `UserSessionManager.kt`: Session owner resolution and DataStore-backed hourly/daily rate limits.
     - `StreamingResponseManager.kt`: Cold `Flow<StreamEvent>` pipeline wrapping network check → quota check → context prep → `aiEngine.streamResponse()`, plus `generateConversationTitle()`.
     - `AIEngine.kt` (`FirebaseAIEngine`): `Firebase.ai.generativeModel(...)` execution, streaming, bounded retry/failover, exception cause-chain unwrapping, and App Check diagnostic probing.
     - `ConversationRepository.kt`: Facade routing Normal Chat (Room/Firestore) vs GF Mode (Room).

2. **Expressive Cloud TTS (`app/src/main/java/com/example/voice/`)**
   - `GeminiExpressiveVoiceEngine.kt`: Calls `Firebase.ai.generativeModel(modelName = "gemini-3.1-flash-tts-preview")` with `@OptIn(PublicPreviewAPI::class)`, `ResponseModality.AUDIO`, voice `"Kore"`, streaming PCM into `AudioTrack` (25s chunk timeout, 2 attempts). Optional device `TextToSpeech` fallback toggle.
   - `SpeechTextNormalizer.kt`: Markdown cleanup, language/emotion detection, chunking, TTS prompt builder.
   - `VoiceController.kt`: Coordinates `SpeechRecognizer` (STT), `GeminiExpressiveVoiceEngine`, Android `TextToSpeech`, and `AudioTrack` playback controls.

3. **Realtime WebRTC Live Voice (OpenAI Realtime API + Node.js Backend)**
   - **Android (`app/src/main/java/com/example/voice/live/`):** `VoiceRepository.kt`, `LiveVoiceManager.kt` (`io.getstream:stream-webrtc-android:1.3.10`), `RealtimeEventParser.kt`, `LiveVoiceViewModel.kt`, `AudioDeviceManager.kt`, `VoicePermissionManager.kt`, `LiveVoiceModels.kt`.
   - **UI (`app/src/main/java/com/example/ui/screens/`):** `LiveVoiceScreen.kt`, `VoiceSettingsScreen.kt`.
   - **Backend (`backend/voice-session-server/`):** Zero-dependency Node.js (`>=20`) HTTP server (`server.mjs`) exposing `GET /health`, `POST /voice/session`, and `POST /voice/preview`. Supports `CHAT_LUFASH_AUTH_SECRET` or Firebase ID token verification (`FIREBASE_PROJECT_ID`). Live unit tests pass **4/4**.

---

## 3. AI Request Execution Flow (Text & Multimodal Chat)

```text
UI (ChatHomeScreen / GfChatScreen)
  └─> MainViewModel.sendMessage() / sendGfMessage()
        ├─> Persist new Conversation + User ChatMessage (Room or Firestore, if chatHistoryEnabled)
        └─> StreamingResponseManager.executeStream(input, settings, activeTool, memoryEnabled, isGuest, gfProfile, gfAdultConfirmed)
              ├─ 1. aiEngine.isNetworkAvailable()  [requires NET_CAPABILITY_INTERNET && NET_CAPABILITY_VALIDATED]
              ├─ 2. sessionManager.checkAndConsumeQuota()  [CONSUMES quota BEFORE API call]
              ├─ 3. contextManager.prepareContext()
              │     ├─ Clean & window history (maxRecentMessages=24, maxHistoryChars=28_000, strict user→model alternation)
              │     ├─ ReasoningPipeline.analyze() → intent, tone, complexity, thinkingLevel, maxOutputTokens
              │     ├─ NormalChatEngine / GFChatEngine.buildSystemInstruction()
              │     ├─ MemoryManager.getConversationSummary() + buildMemoryContextBlock()
              │     └─ ImageUnderstandingManager.prepareMediaPayload() [Bitmap<=1280px, PDF<=12MB, DOCX/text<=24k chars]
              ├─ 4. emit StreamEvent.Started(modelName, stageLabel)
              └─ 5. FirebaseAIEngine.streamResponse(prepared)
                    ├─ Build full systemInstruction (base + reasoning directive + summary + memory)
                    ├─ Build chatHistory + current user Content (images + inlineData PDFs + text)
                    ├─ Candidates:
                    │    [0] primary: context.modelName ("gemini-4-hydrogen"), sanitized thinkingLevel, timeout 60s (90s if MEDIUM/HIGH/media)
                    │    [1] fallback: "gemini-3.5-flash-lite", ThinkingLevel.MINIMAL, timeout 45s
                    ├─ For each candidate:
                    │    ├─ createModel() → Firebase.ai.generativeModel(...)
                    │    ├─ withTimeout(attempt.timeoutMs) { model.startChat(chatHistory).sendMessageStream(userContent).collect { ... } }
                    │    ├─ Empty accumulated text → AiBrainException(EMPTY_RESPONSE)
                    │    ├─ TimeoutCancellationException before first token → failover to fallback
                    │    └─ Exception:
                    │         ├─ Transient (429/503/504/QuotaExceeded/ServerException) & no tokens yet → failover
                    │         └─ Else mapException(); if APP_CHECK_OR_AUTH → probeAppCheckTokenStatus() (30s cached) & throw diagnostic message
                    └─ emit AiStreamDelta → StreamEvent.Delta → StreamEvent.Completed / StreamEvent.Error
        └─> On StreamEvent.Completed (Normal Chat, new conversation, history enabled):
              └─ StreamingResponseManager.generateConversationTitle(prompt)
                    └─ FirebaseAIEngine.generateText(useUtilityModel=true, maxOutputTokens=48)
```

---

## 4. Model Name & Configuration

| Role | Model ID | Default `ThinkingLevel` | Sanitization Rule | Timeout | Max Output Tokens |
| :--- | :--- | :--- | :--- | :--- | :--- |
| Primary Chat | `gemini-4-hydrogen` | `ThinkingLevel.LOW` (or override from `ReasoningPipeline`) | `MINIMAL` forced to `LOW` (`gemini-4-hydrogen` & `gemini-3.8-flash` reject `MINIMAL` with HTTP 400) | `60s` (`90s` if `MEDIUM`/`HIGH` or media attached) | `4096` standard, up to `8192` complex |
| Fallback / Utility Chat | `gemini-3.5-flash-lite` | `ThinkingLevel.MINIMAL` | `MINIMAL` permitted | `45s` (fallback), `30s` (utility) | `48` (title gen), task budget on failover |
| Expressive Cloud TTS | `gemini-3.1-flash-tts-preview` | Not set (audio modality) | `ResponseModality.AUDIO`, voice `"Kore"` | `25s` per chunk (max 2 attempts) | Default |
| Live Voice Realtime (Backend) | `gpt-realtime` (default) | N/A | Via `OPENAI_REALTIME_MODEL` | Backend-controlled | Server-controlled |
| Live Voice Preview TTS (Backend) | `gpt-4o-mini-tts` (default) | N/A | Via `OPENAI_TTS_MODEL` | Backend-controlled | Audio MP3 |
| Live Voice Transcription | `gpt-4o-mini-transcribe` | N/A | In `server.mjs` / `RealtimeEventParser.kt` | Realtime WebRTC | N/A |

---

## 5. Authentication Flow

1. **Google Sign-In (`app/src/main/java/com/example/auth/AuthHelper.kt`):**
   - Uses Jetpack `CredentialManager` with `GetSignInWithGoogleOption` (explicit button) and `GetGoogleIdOption` (silent auto sign-in helper).
   - Reads `R.string.default_web_client_id` (lines 52 and 98), which **must** be generated by the `google-services` plugin from `app/google-services.json`.
   - **Current failure:** Because `app/google-services.json` is missing from `app/`, `R.string.default_web_client_id` is **not generated**, breaking compilation.
2. **Guest Mode (`UserSessionManager.kt` + `PreferencesManager.kt`):**
   - Local-only DataStore session ID (`guest_<id>`); does **not** use `signInAnonymously()`.
   - Guest chats stay in Room (`chat_lufash_guest.db`); GF Mode stays in `chat_lufash_gf.db`.
   - Firestore rules strictly require `request.auth != null && request.auth.uid == userId`.
   - Live Voice backend returns HTTP `401` for unauthenticated Guest users when only `FIREBASE_PROJECT_ID` verification is enabled.

---

## 6. App Check & Firebase Initialization Configuration

- **Call sites:** `MainActivity.onCreate()` (line 41) and `MainActivity.onNewIntent()` (line 53) call `configureAppCheck(this, intent)`.
- **No `Application` subclass** (intentionally omitted so `intent` can deliver `FIREBASE_APPCHECK_DEBUG_TOKEN`).
- **Debug branch (`BuildConfig.DEBUG == true`):**
  1. Ensures `FirebaseApp.initializeApp(appContext)` if no apps exist (returns early with error if `google-services.json` is missing / initialization returns `null`).
  2. Reads `intent?.getStringExtra("FIREBASE_APPCHECK_DEBUG_TOKEN")`, writes synchronously via `.commit()` to `com.google.firebase.appcheck.debug.store.<persistenceKey>`, and clears the cached probe result.
  3. Installs `DebugAppCheckProviderFactory.getInstance()` once (`AtomicBoolean`).
- **Release branch (`BuildConfig.DEBUG == false`):**
  1. Looks up `recaptcha_site_key` resource string from `app/src/main/res/values/firebase_applet_config.xml` (value redacted in ZIP).
  2. Installs `RecaptchaAppCheckProviderFactory.getInstance(siteKey)`.
- **Diagnostic probe (`probeAppCheckTokenStatus()`):**
  - Uses `Mutex` + `PROBE_CACHE_TTL_MS = 30_000L` to coalesce concurrent calls and avoid rate-limiting App Check. Never logs or returns the raw token.

---

## 7. API Access & Gradle Configuration

- **Firebase BoM:** `35.1.0`
- **Key dependencies (`app/build.gradle.kts`, `gradle/libs.versions.toml`):**
  - `firebase-ai`, `firebase-firestore`, `firebase-auth`
  - `firebase-appcheck-recaptcha`, `firebase-appcheck-debug` (`firebase-appcheck-playintegrity` commented out)
  - `androidx-credentials` (`1.5.0`), `androidx-credentials-play-services` (`1.5.0`), `googleid` (`1.1.1`)
  - `stream-webrtc-android` (`1.3.10`)
  - `androidx-room-runtime` / `ktx` / `compiler` (`2.7.0`, KSP `2.3.14`), `androidx-datastore-preferences` (`1.1.7`)
- **Toolchain:** AGP `9.1.1`, Gradle `9.3.1`, Kotlin `2.4.21`, `compileSdk = 37`, `targetSdk = 37`, `minSdk = 24`, Compose BOM `2026.06.01`.
- **Google Services plugin setting (`gradle.properties` + `app/build.gradle.kts`):**
  - `googleServices.missing.passthrough=true` and `MissingGoogleServicesStrategy.WARN` let `:app:processDebugGoogleServices` pass with a warning even when `app/google-services.json` is missing — which hides the root cause until `:app:compileDebugKotlin` fails on `R.string.default_web_client_id`.
- **Secrets plugin (`app/build.gradle.kts`):** Ignores `FIREBASE_APPCHECK_DEBUG_TOKEN`, `VOICE_BACKEND_URL`, `ALLOWED_ORIGINS`, `CHAT_LUFASH_AUTH_SECRET`, `FIREBASE_PROJECT_ID`, `OPENAI_API_KEY`, `OPENAI_REALTIME_MODEL`, `OPENAI_TTS_MODEL`, `RATE_LIMIT_PER_MIN`, `SESSION_TTL_SECONDS`. Exposes `BuildConfig.VOICE_BACKEND_URL` explicitly via quoted `buildConfigField`.
- **Permissions (`AndroidManifest.xml`):** `INTERNET`, `ACCESS_NETWORK_STATE`, `RECORD_AUDIO`, `MODIFY_AUDIO_SETTINGS`, `BLUETOOTH_CONNECT`, `CAMERA`.

---

## 8. Verified Build, Test & Diagnostic Results

### A. Live `compile_applet` Failure (Observed This Session)
```text
> Task :app:compileDebugKotlin FAILED
e: file:///app/src/main/java/com/example/auth/AuthHelper.kt:52:36 Unresolved reference 'default_web_client_id'.
e: file:///app/src/main/java/com/example/auth/AuthHelper.kt:98:36 Unresolved reference 'default_web_client_id'.

FAILURE: Build failed with an exception.
* What went wrong:
Execution failed for task ':app:compileDebugKotlin'.
```
*Root cause:* `app/google-services.json` is missing from `app/` in the current workspace, so the `google-services` Gradle plugin did not generate `R.string.default_web_client_id`.

### B. Current Debug Signing Keystore Fingerprints (Observed This Session via `keytool`)
```text
Owner: CN=Android Debug, O=Android, C=US
Valid from: Wed Dec 30 08:37:04 UTC 2026 until: Mon May 18 08:37:04 UTC 2054
SHA1:   FF:C6:15:4C:3A:16:E9:69:44:A3:07:26:BF:3D:A6:47:C0:24:F4:C9
SHA256: F3:C0:77:FC:DB:9D:46:2D:26:E4:36:06:8A:B5:71:04:F0:5D:CE:8E:94:BC:26:30:0B:85:F5:D6:02:42:4D:B4
```

### C. Backend Voice Server Unit Tests (Observed This Session)
`node --test backend/voice-session-server/server.test.mjs` → **4/4 passed** (540 ms).

### D. Runtime Logs / Device Logcat Stack Traces
**Not available in this environment.** No ADB / Android Emulator access exists in the build container, so runtime `FirebaseAIException`, HTTP 403, and App Check stack traces cannot be captured here.

### E. Error Types Mapped in Code (`AiErrorType`)
`OFFLINE`, `MODEL_UNAVAILABLE`, `APP_CHECK_OR_AUTH`, `RATE_LIMITED`, `LOCAL_QUOTA_EXCEEDED`, `TIMEOUT`, `CONTEXT_TOO_LONG`, `UNSUPPORTED_FILE`, `EMPTY_RESPONSE`, `SERVER_ERROR`, `UNKNOWN`.

---

## 9. Missing or Unconfigured Components

- **`app/google-services.json` — MISSING on disk** (causes immediate build failure on `R.string.default_web_client_id` and prevents Firebase initialization). *Excluded from ZIP rather than fabricated.*
- **`.env` file (persistent populated configuration) — Not configured** (`VOICE_BACKEND_URL` evaluates to `""` unless injected). *Excluded from ZIP for security.*
- **Deployed `backend/voice-session-server` HTTPS URL — Not configured.**
- **Firebase App Check debug token / matching SHA-1 & SHA-256 registration** for `com.aistudio.chatlufash.kqvmnr` against current `debug.keystore` (`FF:C6:15:...` / `F3:C0:77:...`) — **Needs verification/provisioning.**
- **`ResponseStoppedException` / `finishReason` / `promptFeedback.blockReason` handling — Missing** in `AIEngine.kt` and `GeminiExpressiveVoiceEngine.kt`.
- **Device Logcat / runtime crash stack traces — Unavailable** (no ADB/emulator in container).
- **`firebase-appcheck-playintegrity` — Commented out** in `app/build.gradle.kts` (release uses `recaptcha`).
- **`proguard-rules.pro` Firebase/WebRTC keep rules — Not configured** (currently `isMinifyEnabled = false`).
- **Custom `Application` subclass — Intentionally absent** per App Check launch-intent contract.

---

## 10. Recommended Next Steps for External Developer

1. **Restore/provision `app/google-services.json`** for package `com.aistudio.chatlufash.kqvmnr` with the active debug keystore SHA-1 (`FF:C6:15:4C:3A:16:E9:69:44:A3:07:26:BF:3D:A6:47:C0:24:F4:C9`) and SHA-256 (`F3:C0:77:FC:DB:9D:46:2D:26:E4:36:06:8A:B5:71:04:F0:5D:CE:8E:94:BC:26:30:0B:85:F5:D6:02:42:4D:B4`), then rebuild (`./gradlew assembleDebug`).
2. **Verify Firebase AI Logic & App Check** in Firebase Console (API enabled + debug token registered or passed via `FIREBASE_APPCHECK_DEBUG_TOKEN` intent extra).
3. **Capture runtime Logcat** filtered on `FirebaseAIEngine`, `StreamingResponseMgr`, `AppCheckInit`, `GeminiVoiceEngine`, `FirestoreError`, `Auth`, `LiveVoiceManager`.
4. **Add `ResponseStoppedException` / `finishReason` / `blockReason` inspection** in `AIEngine.kt`, and consider relaxing `NET_CAPABILITY_VALIDATED` and moving quota consumption until after validation/preflight succeeds.
5. **Deploy `backend/voice-session-server`** and configure `VOICE_BACKEND_URL` if testing OpenAI Realtime Live Voice.

---

## 11. Complete List of Files Collected in `CHAT_LUFASH_AI_LOGIC_DIAGNOSTIC.zip`

The archive preserves exact relative paths from the project root (**59 entries total**: this report + 58 real workspace files):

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
- `app/src/main/AndroidManifest.xml`
- `app/src/main/res/values/firebase_applet_config.xml` *(REDACTED: `recaptcha_site_key`)*
- `app/src/main/res/values/strings.xml`
- `app/src/main/res/xml/file_paths.xml`
- `app/src/main/java/com/example/MainActivity.kt`
- `app/src/main/java/com/example/ui/MainViewModel.kt`
- `app/src/main/java/com/example/ui/screens/LiveVoiceScreen.kt`
- `app/src/main/java/com/example/ui/screens/VoiceSettingsScreen.kt`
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

**Intentionally omitted:**
- `app/google-services.json` *(missing on disk in current workspace — listed as missing above)*
- `.env` *(excluded for security; never archive secret env files)*
- `debug.keystore`, `debug.keystore.base64` *(keystores strictly excluded)*
- Build outputs, `.gradle`, caches, and large image/font/binary assets
