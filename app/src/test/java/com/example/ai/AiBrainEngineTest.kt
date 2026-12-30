package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ChatDatabase
import com.example.data.local.GfChatDatabase
import com.example.data.local.GfChatRepository
import com.example.data.local.GuestChatRepository
import com.example.data.model.AppSettings
import com.example.data.model.AttachmentItem
import com.example.data.model.AttachmentType
import com.example.data.model.ChatMessage
import com.example.data.model.Conversation
import com.example.data.model.GfProfile
import com.example.data.model.MessageRole
import com.example.data.model.PromptTool
import com.example.data.model.UserSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.voice.VoiceController
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private class FakeAiEngine(
    override var config: AiModelConfig = AiModelConfig(),
    var online: Boolean = true,
    var replyChunks: List<String> = listOf("Hello ", "from ", "test engine."),
    var failureToThrow: Throwable? = null
) : AIEngine {
    var lastContext: PreparedAiContext? = null
    var lastGeneratePrompt: String? = null

    override fun isNetworkAvailable(): Boolean = online

    override fun streamResponse(context: PreparedAiContext): Flow<AiStreamDelta> = flow {
        lastContext = context
        if (!online) {
            throw AiBrainException(AiErrorType.OFFLINE, "No internet connection.")
        }
        failureToThrow?.let { throw it }
        var acc = ""
        for (chunk in replyChunks) {
            acc += chunk
            emit(AiStreamDelta(deltaText = chunk, accumulatedText = acc, modelName = config.primaryModelName))
        }
    }

    override suspend fun generateText(
        systemInstruction: String,
        prompt: String,
        useUtilityModel: Boolean,
        maxOutputTokens: Int
    ): String {
        lastGeneratePrompt = prompt
        if (!online) {
            throw AiBrainException(AiErrorType.OFFLINE, "No internet connection.")
        }
        failureToThrow?.let { throw it }
        return "Summary: key facts preserved"
    }

    override fun updateConfig(newConfig: AiModelConfig) {
        config = newConfig
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiBrainEngineTest {

    private lateinit var context: Context
    private lateinit var memoryDb: MemoryDatabase
    private lateinit var guestDb: ChatDatabase
    private lateinit var gfDb: GfChatDatabase
    private lateinit var memoryManager: MemoryManager
    private lateinit var guestRepo: GuestChatRepository
    private lateinit var gfRepo: GfChatRepository
    private lateinit var fakeEngine: FakeAiEngine
    private lateinit var normalEngine: NormalChatEngine
    private lateinit var gfEngine: GFChatEngine
    private lateinit var imageManager: ImageUnderstandingManager
    private lateinit var contextManager: ContextManager
    private lateinit var sessionManager: UserSessionManager
    private lateinit var streamingManager: StreamingResponseManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        memoryDb = Room.inMemoryDatabaseBuilder(context, MemoryDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        guestDb = Room.inMemoryDatabaseBuilder(context, ChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        gfDb = Room.inMemoryDatabaseBuilder(context, GfChatDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        fakeEngine = FakeAiEngine()
        memoryManager = MemoryManager(memoryDb.memoryDao(), fakeEngine)
        guestRepo = GuestChatRepository(guestDb.chatDao())
        gfRepo = GfChatRepository(gfDb.gfChatDao())
        normalEngine = NormalChatEngine()
        gfEngine = GFChatEngine()
        imageManager = ImageUnderstandingManager(context)
        contextManager = ContextManager(fakeEngine, normalEngine, gfEngine, memoryManager, imageManager)
        sessionManager = UserSessionManager(preferences = null)
        streamingManager = StreamingResponseManager(fakeEngine, contextManager, sessionManager)
    }

    @After
    fun tearDown() {
        memoryDb.close()
        guestDb.close()
        gfDb.close()
    }

    // TEST 1: Complex Hindi question routing & streamed response
    @Test
    fun test01_complexHindiQuestion_preservesLanguageAndStreams() = runTest {
        fakeEngine.replyChunks = listOf("क्वांटम उलझाव ", "एक ऐसी घटना है...")
        val events = streamingManager.executeStream(
            input = EngineContextInput(
                mode = AiMode.NORMAL,
                ownerId = "guest_1",
                conversationId = "conv_hi",
                historyMessages = emptyList(),
                userPrompt = "क्वांटम उलझाव और सामान्य सापेक्षता में क्या अंतर है? सरल हिंदी में समझाइए।",
                attachments = emptyList()
            ),
            settings = AppSettings(language = "Hindi"),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true
        ).toList()

        val completed = events.filterIsInstance<StreamEvent.Completed>().firstOrNull()
        assertNotNull(completed)
        assertTrue(completed!!.fullText.contains("क्वांटम उलझाव"))
        assertTrue(fakeEngine.lastContext!!.systemInstruction.contains("Hindi"))
        assertEquals("gemini-4-hydrogen", fakeEngine.lastContext!!.modelName)
    }

    // TEST 2: Follow-up question preserves earlier conversation context
    @Test
    fun test02_followUpQuestion_retainsPreviousConversationContext() = runTest {
        val history = listOf(
            ChatMessage(
                id = "m1",
                conversationId = "conv_followup",
                role = MessageRole.USER,
                content = "Explain Kotlin Coroutines vs Threads."
            ),
            ChatMessage(
                id = "m2",
                conversationId = "conv_followup",
                role = MessageRole.ASSISTANT,
                content = "Coroutines are lightweight suspending tasks, whereas OS threads are heavier."
            )
        )
        streamingManager.executeStream(
            input = EngineContextInput(
                mode = AiMode.NORMAL,
                ownerId = "guest_1",
                conversationId = "conv_followup",
                historyMessages = history,
                userPrompt = "Give me a code example of that one.",
                attachments = emptyList()
            ),
            settings = AppSettings(language = "English"),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true
        ).toList()

        val sentTurns = fakeEngine.lastContext!!.historyTurns
        assertEquals(2, sentTurns.size)
        assertTrue(sentTurns[0].isUser)
        assertTrue(sentTurns[0].text.contains("Coroutines vs Threads"))
        assertFalse(sentTurns[1].isUser)
        assertTrue(sentTurns[1].text.contains("lightweight suspending tasks"))
    }

    // TEST 3: New conversation excludes unrelated previous conversation context
    @Test
    fun test03_newConversation_doesNotLeakPreviousConversation() = runTest {
        val unrelatedHistory = listOf(
            ChatMessage(
                id = "old1",
                conversationId = "conv_old",
                role = MessageRole.USER,
                content = "My secret project codename is ORION-99."
            ),
            ChatMessage(
                id = "old2",
                conversationId = "conv_old",
                role = MessageRole.ASSISTANT,
                content = "Got it, ORION-99."
            )
        )
        streamingManager.executeStream(
            input = EngineContextInput(
                mode = AiMode.NORMAL,
                ownerId = "guest_1",
                conversationId = "conv_new",
                historyMessages = unrelatedHistory,
                userPrompt = "What is the weather in Tokyo?",
                attachments = emptyList()
            ),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true
        ).toList()

        assertTrue(fakeEngine.lastContext!!.historyTurns.isEmpty())
        assertNull(fakeEngine.lastContext!!.summaryContext)
    }

    // TEST 4: Upload an image and verify multimodal payload + unsupported file rejection
    @Test
    fun test04_imageUnderstandingAndUnsupportedFileHandling() = runTest {
        val imgFile = File(context.cacheDir, "test_sample.png")
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        FileOutputStream(imgFile).use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        val imageAttachment = AttachmentItem(
            id = "att_img",
            uriString = android.net.Uri.fromFile(imgFile).toString(),
            name = "test_sample.png",
            mimeType = "image/png",
            type = AttachmentType.IMAGE
        )

        val events = streamingManager.executeStream(
            input = EngineContextInput(
                mode = AiMode.NORMAL,
                ownerId = "guest_1",
                conversationId = "conv_img",
                historyMessages = emptyList(),
                userPrompt = "What is in this image?",
                attachments = listOf(imageAttachment)
            ),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true
        ).toList()

        assertTrue(events.any { it is StreamEvent.Completed })
        assertEquals(1, fakeEngine.lastContext!!.mediaPayload.images.size)
        assertEquals("test_sample.png", fakeEngine.lastContext!!.mediaPayload.images[0].name)

        // Verify unsupported binary file raises understandable UNSUPPORTED_FILE error
        val badFile = File(context.cacheDir, "archive.exe")
        badFile.writeBytes(byteArrayOf(0, 1, 2, 3))
        val badAttachment = AttachmentItem(
            id = "att_bad",
            uriString = android.net.Uri.fromFile(badFile).toString(),
            name = "archive.exe",
            mimeType = "application/x-msdownload",
            type = AttachmentType.FILE
        )
        val errEvents = streamingManager.executeStream(
            input = EngineContextInput(
                mode = AiMode.NORMAL,
                ownerId = "guest_1",
                conversationId = "conv_bad",
                historyMessages = emptyList(),
                userPrompt = "Read this file",
                attachments = listOf(badAttachment)
            ),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true
        ).toList()
        val err = errEvents.filterIsInstance<StreamEvent.Error>().firstOrNull()
        assertNotNull(err)
        assertEquals(AiErrorType.UNSUPPORTED_FILE, err!!.errorType)

        imgFile.delete()
        badFile.delete()
    }

    // TEST 5: Kotlin code generation & debugging context preserved
    @Test
    fun test05_kotlinCodeGenerationAndDebugging() = runTest {
        fakeEngine.replyChunks = listOf("```kotlin\nfun safeDiv(a: Int, b: Int) = if (b == 0) 0 else a / b\n```")
        val events = streamingManager.executeStream(
            input = EngineContextInput(
                mode = AiMode.NORMAL,
                ownerId = "guest_1",
                conversationId = "conv_code",
                historyMessages = emptyList(),
                userPrompt = "Fix this Kotlin division by zero bug and write a clean helper.",
                attachments = emptyList()
            ),
            settings = AppSettings(),
            activeTool = PromptTool.CODE_MODE,
            memoryEnabled = true,
            isGuest = true
        ).toList()

        val completed = events.filterIsInstance<StreamEvent.Completed>().first()
        assertTrue(completed.fullText.contains("```kotlin"))
        assertTrue(fakeEngine.lastContext!!.systemInstruction.contains("Code Mode"))
        assertTrue(fakeEngine.lastContext!!.systemInstruction.contains("Kotlin"))
    }

    // TEST 6: Switching between Hindi and English updates system instructions
    @Test
    fun test06_switchBetweenHindiAndEnglish() = runTest {
        streamingManager.executeStream(
            input = EngineContextInput(AiMode.NORMAL, "guest_1", "c_lang", emptyList(), "Namaste", emptyList()),
            settings = AppSettings(language = "Hindi"),
            activeTool = null,
            memoryEnabled = false,
            isGuest = true
        ).toList()
        assertTrue(fakeEngine.lastContext!!.systemInstruction.contains("Default preferred language: Hindi"))

        streamingManager.executeStream(
            input = EngineContextInput(AiMode.NORMAL, "guest_1", "c_lang", emptyList(), "Hello", emptyList()),
            settings = AppSettings(language = "English"),
            activeTool = null,
            memoryEnabled = false,
            isGuest = true
        ).toList()
        assertTrue(fakeEngine.lastContext!!.systemInstruction.contains("Default preferred language: English"))
    }

    // TEST 7: Strict isolation between Normal Chat and GF Mode memories & histories
    @Test
    fun test07_normalAndGfMemoriesRemainStrictlyIsolated() = runTest {
        val guestSession = UserSession.Guest("guest_iso")
        val normalOwner = sessionManager.resolveMemoryOwnerId(guestSession, AiMode.NORMAL)
        val gfOwner = sessionManager.resolveMemoryOwnerId(guestSession, AiMode.GF)

        memoryManager.saveApprovedMemory(AiMode.NORMAL, normalOwner, "Work", "TechStack", "Kotlin + Jetpack Compose")
        memoryManager.saveApprovedMemory(AiMode.GF, gfOwner, "Romantic", "FavoriteSong", "Tum Hi Ho")

        // Run Normal Chat turn
        streamingManager.executeStream(
            input = EngineContextInput(AiMode.NORMAL, normalOwner, "norm_1", emptyList(), "Hi", emptyList()),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true
        ).toList()
        val normalMem = fakeEngine.lastContext!!.memoryContext.orEmpty()
        assertTrue(normalMem.contains("Kotlin + Jetpack Compose"))
        assertFalse(normalMem.contains("Tum Hi Ho"))

        // Run GF Mode turn
        val gfProfile = GfProfile(name = "Aisha", userNickname = "Jaan", photoPath = "/tmp/aisha.jpg")
        streamingManager.executeStream(
            input = EngineContextInput(AiMode.GF, gfOwner, "gf_1", emptyList(), "Hey", emptyList()),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true,
            gfProfile = gfProfile,
            gfAdultConfirmed = true
        ).toList()
        val gfSys = fakeEngine.lastContext!!.systemInstruction
        val gfMem = fakeEngine.lastContext!!.memoryContext.orEmpty()
        assertTrue(gfMem.contains("Tum Hi Ho"))
        assertFalse(gfMem.contains("Kotlin + Jetpack Compose"))
        assertTrue(gfSys.contains("Aisha"))
        assertTrue(gfSys.contains("Jaan"))
        assertTrue(gfSys.contains("virtual AI"))
        assertTrue(gfSys.contains("never claim to be a real human"))

        // Verify conversation histories are stored in separate DBs
        guestRepo.createConversation("guest_iso", Conversation("norm_1", "Work Chat"))
        gfRepo.createConversation(Conversation("gf_1", "Sweet Chat"))
        assertEquals(1, guestRepo.observeConversations("guest_iso").first().size)
        assertEquals("norm_1", guestRepo.observeConversations("guest_iso").first()[0].id)
        assertEquals(1, gfRepo.observeConversations().first().size)
        assertEquals("gf_1", gfRepo.observeConversations().first()[0].id)
    }

    // TEST 8: Close and reopen persistence (Room DB file restoration)
    @Test
    fun test08_closeAndReopenRestoresSavedConversationsAndMemories() = runTest {
        val guestDbName = "reopen_test_guest.db"
        val memDbName = "reopen_test_mem.db"
        context.deleteDatabase(guestDbName)
        context.deleteDatabase(memDbName)

        // First launch: persist conversation, message, and memory
        val db1 = Room.databaseBuilder(context, ChatDatabase::class.java, guestDbName).allowMainThreadQueries().build()
        val repo1 = GuestChatRepository(db1.chatDao())
        repo1.createConversation("g_persist", Conversation("conv_p1", "Saved Thread"))
        repo1.saveMessage(ChatMessage("mp1", "conv_p1", MessageRole.USER, "Remember this message"))
        db1.close()

        val mDb1 = Room.databaseBuilder(context, MemoryDatabase::class.java, memDbName).allowMainThreadQueries().build()
        val mMgr1 = MemoryManager(mDb1.memoryDao(), fakeEngine)
        mMgr1.saveApprovedMemory(AiMode.NORMAL, "g_persist", "User", "City", "Mumbai")
        mDb1.close()

        // Second launch (simulated app reopen): verify restored
        val db2 = Room.databaseBuilder(context, ChatDatabase::class.java, guestDbName).allowMainThreadQueries().build()
        val repo2 = GuestChatRepository(db2.chatDao())
        val convs = repo2.observeConversations("g_persist").first()
        val msgs = repo2.observeMessages("conv_p1").first()
        assertEquals(1, convs.size)
        assertEquals("Saved Thread", convs[0].title)
        assertEquals(1, msgs.size)
        assertEquals("Remember this message", msgs[0].content)
        db2.close()

        val mDb2 = Room.databaseBuilder(context, MemoryDatabase::class.java, memDbName).allowMainThreadQueries().build()
        val mMgr2 = MemoryManager(mDb2.memoryDao(), fakeEngine)
        val restoredMemories = mMgr2.getApprovedMemories(AiMode.NORMAL, "g_persist")
        assertEquals(1, restoredMemories.size)
        assertEquals("Mumbai", restoredMemories[0].value)
        mDb2.close()

        context.deleteDatabase(guestDbName)
        context.deleteDatabase(memDbName)
    }

    // TEST 9: Guest Mode works without Google login and enforces rate limits
    @Test
    fun test09_guestModeWorksWithoutLoginAndTracksRateLimit() = runTest {
        val strictConfig = AiModelConfig(guestHourlyLimit = 2, guestDailyLimit = 5)
        fakeEngine.updateConfig(strictConfig)

        val first = streamingManager.executeStream(
            input = EngineContextInput(AiMode.NORMAL, "guest_only", "cg1", emptyList(), "Hi 1", emptyList()),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true
        ).toList()
        assertTrue(first.any { it is StreamEvent.Completed })

        val second = streamingManager.executeStream(
            input = EngineContextInput(AiMode.NORMAL, "guest_only", "cg1", emptyList(), "Hi 2", emptyList()),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true
        ).toList()
        assertTrue(second.any { it is StreamEvent.Completed })

        val third = streamingManager.executeStream(
            input = EngineContextInput(AiMode.NORMAL, "guest_only", "cg1", emptyList(), "Hi 3", emptyList()),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true
        ).toList()
        val err = third.filterIsInstance<StreamEvent.Error>().firstOrNull()
        assertNotNull(err)
        assertEquals(AiErrorType.LOCAL_QUOTA_EXCEEDED, err!!.errorType)
    }

    // TEST 10: Disconnected internet reports clear error (never fake AI answer)
    @Test
    fun test10_offlineReturnsClearErrorNotFakeAnswer() = runTest {
        fakeEngine.online = false
        val events = streamingManager.executeStream(
            input = EngineContextInput(AiMode.NORMAL, "guest_off", "c_off", emptyList(), "Hello?", emptyList()),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = true,
            isGuest = true
        ).toList()

        assertTrue(events.none { it is StreamEvent.Completed })
        assertTrue(events.none { it is StreamEvent.Delta })
        val err = events.filterIsInstance<StreamEvent.Error>().firstOrNull()
        assertNotNull(err)
        assertEquals(AiErrorType.OFFLINE, err!!.errorType)
        assertTrue(err.message.contains("internet", ignoreCase = true))
    }

    // Extra: Verify MODEL_UNAVAILABLE is reported transparently without silent substitution
    @Test
    fun test_modelUnavailableReportsErrorTransparently() = runTest {
        val mapped = FirebaseAIEngine.mapException(
            RuntimeException("HTTP 404: model gemini-4-hydrogen is not found"),
            "gemini-4-hydrogen"
        )
        assertEquals(AiErrorType.MODEL_UNAVAILABLE, mapped.type)
        assertTrue(mapped.message.contains("gemini-4-hydrogen"))
        assertTrue(mapped.message.contains("No substitute model was used"))
    }

    // TEST 11: Valid .docx document extracts readable text from word/document.xml
    @Test
    fun test11_validDocxAttachment_extractsReadableText() = runTest {
        val docxFile = File(context.cacheDir, "sample_notes.docx")
        ZipOutputStream(FileOutputStream(docxFile)).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            val xml = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>Hello from Chat Lufash</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Item</w:t></w:r><w:r><w:tab/></w:r><w:r><w:t>Value</w:t></w:r></w:p>
                  </w:body>
                </w:document>
            """.trimIndent()
            zos.write(xml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val attachment = AttachmentItem(
            id = "att_docx",
            uriString = android.net.Uri.fromFile(docxFile).toString(),
            name = "sample_notes.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            type = AttachmentType.FILE
        )

        val payload = imageManager.prepareMediaPayload(listOf(attachment))
        assertEquals(1, payload.textSnippets.size)
        val extracted = payload.textSnippets[0]
        assertTrue(extracted.contains("Hello from Chat Lufash"))
        assertTrue(extracted.contains("Item\tValue"))

        docxFile.delete()
    }

    // TEST 12: Corrupted .docx document reports clear UNSUPPORTED_FILE error
    @Test
    fun test12_corruptedDocxAttachment_reportsUnsupportedFileError() = runTest {
        val badDocx = File(context.cacheDir, "broken.docx")
        badDocx.writeBytes(byteArrayOf(0x13, 0x37, 0x42, 0x00, 0xFF.toByte()))

        val attachment = AttachmentItem(
            id = "att_bad_docx",
            uriString = android.net.Uri.fromFile(badDocx).toString(),
            name = "broken.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            type = AttachmentType.FILE
        )

        val events = streamingManager.executeStream(
            input = EngineContextInput(
                mode = AiMode.NORMAL,
                ownerId = "guest_docx",
                conversationId = "conv_bad_docx",
                historyMessages = emptyList(),
                userPrompt = "Summarize this document",
                attachments = listOf(attachment)
            ),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = false,
            isGuest = true
        ).toList()

        val err = events.filterIsInstance<StreamEvent.Error>().firstOrNull()
        assertNotNull(err)
        assertEquals(AiErrorType.UNSUPPORTED_FILE, err!!.errorType)
        assertTrue(err.message.contains("broken.docx"))

        badDocx.delete()
    }

    // TEST 13: VoiceController locale mapping (Hinglish/Hindi/English) and async Gemini TTS state transitions
    @Test
    fun test13_voiceController_hinglishLocalesAndPauseResumeState() {
        val voice = VoiceController(context)
        try {
            assertEquals(Locale.forLanguageTag("en-IN"), voice.localeForLanguage("Hinglish"))
            assertEquals(Locale.forLanguageTag("hi-IN"), voice.localeForLanguage("Hindi"))
            assertEquals(Locale.forLanguageTag("en-IN"), voice.localeForLanguage("English"))
            assertTrue(voice.state.value.engineLabel.contains("Kore"))

            voice.speak(
                text = "अरे वाह! That's really amazing. चलिए, अब इसे शुरू करते हैं।",
                messageId = "msg_voice_1",
                languageName = "Hinglish",
                speechRate = 1.0f
            )
            assertEquals("msg_voice_1", voice.state.value.speakingMessageId)
            assertEquals("hi-IN", voice.state.value.activeLanguageCode)
            assertEquals(com.example.voice.VoiceEmotion.HAPPY_EXCITED, voice.state.value.activeEmotion)

            voice.stopSpeaking()
            assertFalse(voice.state.value.isSynthesizing)
            assertFalse(voice.state.value.isSpeaking)
            assertFalse(voice.state.value.isPaused)
            assertNull(voice.state.value.speakingMessageId)
        } finally {
            voice.release()
        }
    }

    // TEST 14: App Check & auth diagnostic mapping surfaces real reason while redacting raw tokens
    @Test
    fun test14_appCheckAndAuthDiagnostics_redactTokensAndSurfaceReason() {
        val fakeToken = "eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9_SUPER_SECRET_TOKEN_1234567890"
        val tokenDiag = com.example.data.remote.AppCheckTokenDiagnostic(
            providerName = "DebugAppCheckProviderFactory",
            isInitialized = true,
            tokenAcquired = false,
            detail = "FirebaseException: Error returned from API. code: 403"
        )
        val mapped = FirebaseAIEngine.mapException(
            RuntimeException("HTTP 403 App Check token rejected: $fakeToken"),
            "gemini-4-hydrogen",
            appCheckDiagnostic = tokenDiag
        )
        assertEquals(AiErrorType.APP_CHECK_OR_AUTH, mapped.type)
        assertFalse(mapped.message.contains(fakeToken))
        assertTrue(mapped.message.contains("[redacted]"))
        assertTrue(mapped.message.contains("403"))

        val apiDisabled = FirebaseAIEngine.mapException(
            RuntimeException("SERVICE_DISABLED: API not enabled for project gen-lang-client-0798556636"),
            "gemini-4-hydrogen"
        )
        assertEquals(AiErrorType.APP_CHECK_OR_AUTH, apiDisabled.type)
        assertTrue(apiDisabled.message.contains("Enable the Firebase AI Logic API"))
    }

    // TEST 15: Hindi, Hinglish, and English test sentences + normalization + emotion + long chunking
    @Test
    fun test15_speechTextNormalizer_hindiHinglishEnglishAndEmotions() {
        val hi = com.example.voice.SpeechTextNormalizer.prepareForSpeech(
            "नमस्ते! आज आप कैसे हैं? मैं आपकी मदद करने के लिए यहाँ हूँ।",
            "Hindi"
        )
        assertEquals(com.example.voice.DetectedSpeechLanguage.HINDI, hi.detectedLanguage)
        assertEquals("hi-IN", hi.detectedLanguage.languageCode)

        val hinglish = com.example.voice.SpeechTextNormalizer.prepareForSpeech(
            "अरे वाह! That's really amazing. चलिए, अब इसे शुरू करते हैं।",
            "Hinglish"
        )
        assertEquals(com.example.voice.DetectedSpeechLanguage.HINGLISH, hinglish.detectedLanguage)
        assertEquals("hi-IN", hinglish.detectedLanguage.languageCode)
        assertEquals(com.example.voice.VoiceEmotion.HAPPY_EXCITED, hinglish.emotion)

        val en = com.example.voice.SpeechTextNormalizer.prepareForSpeech(
            "Hello! I'm CHAT LUFASH. It's really nice talking to you.",
            "English"
        )
        assertEquals(com.example.voice.DetectedSpeechLanguage.ENGLISH, en.detectedLanguage)
        assertEquals("en-IN", en.detectedLanguage.languageCode)

        val normalized = com.example.voice.SpeechTextNormalizer.normalizeText(
            "Meeting on 24/12/2026 with Dr. Sharma about ₹500 (50% discount) vs. normal rate."
        )
        assertTrue(normalized.contains("24 December 2026"))
        assertTrue(normalized.contains("Doctor Sharma"))
        assertTrue(normalized.contains("rupees"))
        assertTrue(normalized.contains("percent"))
        assertTrue(normalized.contains("versus"))

        assertEquals(
            com.example.voice.VoiceEmotion.EMPATHETIC_SAD,
            com.example.voice.SpeechTextNormalizer.detectEmotion("I'm so sorry you're feeling lonely and hurt today.")
        )
        assertEquals(
            com.example.voice.VoiceEmotion.ROMANTIC_PLAYFUL,
            com.example.voice.SpeechTextNormalizer.detectEmotion("Hey Jaan, that was such a cute and romantic message.")
        )
        assertEquals(
            com.example.voice.VoiceEmotion.CALM_REASSURING,
            com.example.voice.SpeechTextNormalizer.detectEmotion("Just breathe slowly and relax, sab theek ho jayega.")
        )
        assertEquals(
            com.example.voice.VoiceEmotion.SERIOUS_PROFESSIONAL,
            com.example.voice.SpeechTextNormalizer.detectEmotion("Warning: Review the database security policy carefully.")
        )

        val longText = (1..20).joinToString(" ") { "This is sentence number $it explaining a long topic clearly." }
        val longChunks = com.example.voice.SpeechTextNormalizer.splitIntoNaturalChunks(longText, maxChars = 200)
        assertTrue(longChunks.size > 3)
        assertTrue(longChunks.all { it.length <= 200 })

        val ttsPrompt = com.example.voice.SpeechTextNormalizer.buildTtsPrompt(
            chunkText = hinglish.chunks.first(),
            language = hinglish.detectedLanguage,
            emotion = hinglish.emotion,
            speechRate = 1.0f
        )
        assertTrue(ttsPrompt.contains("CHAT LUFASH permanent Indian female voice"))
        assertTrue(ttsPrompt.contains("verbatim"))
    }

    // TEST 16: Normal Chat & GF Mode mature adult personality + safety boundaries
    @Test
    fun test16_adultRomanticConversationInstructions_andSafetyRules() {
        val normalPrompt = normalEngine.buildSystemInstruction(AppSettings(language = "Hinglish"), null)
        assertTrue(normalPrompt.contains("Mature & Romantic Conversation Support"))
        assertTrue(normalPrompt.contains("sexual health"))
        assertTrue(normalPrompt.contains("consenting adults (18+)"))
        assertTrue(normalPrompt.contains("Never sexualize minors"))
        assertTrue(normalPrompt.contains("Indian female"))

        val gfProfile = GfProfile(name = "Aisha", userNickname = "Jaan", photoPath = "/tmp/aisha.jpg")
        val gfAdult = gfEngine.buildSystemInstruction(gfProfile, null, adultConfirmed = true)
        assertTrue(gfAdult.contains("18+ Confirmed"))
        assertTrue(gfAdult.contains("sensual"))
        assertTrue(gfAdult.contains("Never sexualize minors"))
        assertTrue(gfAdult.contains("Indian female voice"))
    }

    // TEST 17: GeminiExpressiveVoiceEngine WAV header stripping & sample rate parsing
    @Test
    fun test17_geminiVoiceEngine_stripsWavHeaderAndParsesSampleRate() {
        val engine = com.example.voice.GeminiExpressiveVoiceEngine(context)
        val raw = ByteArray(48)
        raw[0] = 'R'.code.toByte(); raw[1] = 'I'.code.toByte(); raw[2] = 'F'.code.toByte(); raw[3] = 'F'.code.toByte()
        raw[8] = 'W'.code.toByte(); raw[9] = 'A'.code.toByte(); raw[10] = 'V'.code.toByte(); raw[11] = 'E'.code.toByte()
        val rate = 24000
        raw[24] = (rate and 0xFF).toByte()
        raw[25] = ((rate shr 8) and 0xFF).toByte()
        raw[26] = ((rate shr 16) and 0xFF).toByte()
        raw[27] = ((rate shr 24) and 0xFF).toByte()

        val wavDecoded = engine.normalizePcmAudio(raw, "audio/wav")
        assertEquals(4, wavDecoded.pcmBytes.size)
        assertEquals(24000, wavDecoded.sampleRate)

        val l16Decoded = engine.normalizePcmAudio(byteArrayOf(1, 2, 3, 4), "audio/L16;rate=16000")
        assertEquals(4, l16Decoded.pcmBytes.size)
        assertEquals(16000, l16Decoded.sampleRate)
    }

    // TEST 18: ReasoningPipeline classifies intent, language, tone, complexity, ambiguity, and safe ThinkingLevel
    @Test
    fun test18_reasoningPipeline_classifiesIntentLanguageComplexityAndSafeThinkingLevel() {
        val config = AiModelConfig()

        val codingAnalysis = ReasoningPipeline.analyze(
            mode = AiMode.NORMAL,
            prompt = "Debug this Kotlin coroutine flow crash and compare StateFlow vs SharedFlow with pros and cons",
            historyMessages = emptyList(),
            attachments = emptyList(),
            settings = AppSettings(language = "English"),
            activeTool = PromptTool.CODE_MODE,
            config = config
        )
        assertEquals(UserIntent.CODING_AND_DEBUG, codingAnalysis.intent)
        assertEquals(ReasoningStrategy.CODE_AND_DEBUG, codingAnalysis.strategy)
        assertTrue(codingAnalysis.thinkingLevel != com.google.firebase.ai.type.ThinkingLevel.MINIMAL)
        assertEquals(config.maxComplexOutputTokens, codingAnalysis.recommendedMaxOutputTokens)
        assertEquals("Analyzing code…", codingAnalysis.stageLabel)
        assertTrue(codingAnalysis.toPromptDirective().contains("Never expose private internal reasoning"))

        val hinglishHumor = ReasoningPipeline.analyze(
            mode = AiMode.NORMAL,
            prompt = "Yaar kya mast joke tha haha, mujhe aur batao",
            historyMessages = emptyList(),
            attachments = emptyList(),
            settings = AppSettings(language = "English"),
            activeTool = null,
            config = config
        )
        assertEquals(DetectedInputLanguage.HINGLISH, hinglishHumor.detectedLanguage)
        assertEquals(ConversationTone.PLAYFUL_HUMOR, hinglishHumor.tone)
        assertTrue(hinglishHumor.toPromptDirective().contains("joking"))

        val mathAnalysis = ReasoningPipeline.analyze(
            mode = AiMode.NORMAL,
            prompt = "Solve the equation and calculate compound interest for 10000 at 8% over 5 years",
            historyMessages = emptyList(),
            attachments = emptyList(),
            settings = AppSettings(language = "English"),
            activeTool = null,
            config = config
        )
        assertEquals(UserIntent.MATH_AND_LOGIC, mathAnalysis.intent)
        assertEquals(ReasoningStrategy.STEP_BY_STEP, mathAnalysis.strategy)
        assertEquals(com.google.firebase.ai.type.ThinkingLevel.MEDIUM, mathAnalysis.thinkingLevel)
        assertEquals("Working through steps…", mathAnalysis.stageLabel)

        val hindiAnalysis = ReasoningPipeline.analyze(
            mode = AiMode.GF,
            prompt = "आज बहुत अच्छा लग रहा है तुमसे बात करके",
            historyMessages = emptyList(),
            attachments = emptyList(),
            settings = AppSettings(language = "Hindi"),
            activeTool = null,
            config = config
        )
        assertEquals(DetectedInputLanguage.HINDI, hindiAnalysis.detectedLanguage)
        assertEquals(ReasoningStrategy.COMPANION, hindiAnalysis.strategy)
        assertEquals("Typing…", hindiAnalysis.stageLabel)
    }

    // TEST 19: MemoryManager updateMemory preserves id/createdAt and relevance ranking isolates modes
    @Test
    fun test19_memoryManager_updatePreservesIdentityAndRelevanceRankingRespectsIsolation() = runTest {
        val original = memoryManager.saveApprovedMemory(
            mode = AiMode.NORMAL,
            ownerId = "user_brain2",
            category = "Project",
            key = "Android App",
            value = "Building Chat Lufash in Kotlin"
        )
        val unrelated = memoryManager.saveApprovedMemory(
            mode = AiMode.NORMAL,
            ownerId = "user_brain2",
            category = "Topic",
            key = "Gardening",
            value = "Watering basil plants every morning"
        )
        val gfSecret = memoryManager.saveApprovedMemory(
            mode = AiMode.GF,
            ownerId = "user_brain2",
            category = "Preference",
            key = "Kotlin Secret",
            value = "GF private note should never leak"
        )

        val updated = memoryManager.updateMemory(
            id = original.id,
            mode = AiMode.NORMAL,
            ownerId = "user_brain2",
            category = "Project",
            key = "CHAT LUFASH",
            value = "Upgrading Kotlin Compose AI Brain 2.0"
        )
        assertEquals(original.id, updated.id)
        assertEquals(original.createdAtMillis, updated.createdAtMillis)
        assertEquals("CHAT LUFASH", updated.key)
        assertEquals("Upgrading Kotlin Compose AI Brain 2.0", updated.value)

        val rankedBlock = memoryManager.buildMemoryContextBlock(
            mode = AiMode.NORMAL,
            ownerId = "user_brain2",
            enabled = true,
            maxEntries = 1,
            queryHint = "Help me with Kotlin Compose"
        )
        assertNotNull(rankedBlock)
        assertTrue(rankedBlock!!.contains("CHAT LUFASH"))
        assertFalse(rankedBlock.contains(unrelated.value))
        assertFalse(rankedBlock.contains(gfSecret.value))
    }

    // TEST 20: ThinkingLevel guard forbids MINIMAL on gemini-4-hydrogen & isTransientAiFailure filters accurately
    @Test
    fun test20_aiEngine_thinkingLevelGuardAndTransientFailureClassification() {
        assertEquals(
            com.google.firebase.ai.type.ThinkingLevel.LOW,
            FirebaseAIEngine.sanitizeThinkingLevel(
                "gemini-4-hydrogen",
                com.google.firebase.ai.type.ThinkingLevel.MINIMAL
            )
        )
        assertEquals(
            com.google.firebase.ai.type.ThinkingLevel.LOW,
            FirebaseAIEngine.sanitizeThinkingLevel(
                "gemini-3.8-flash",
                com.google.firebase.ai.type.ThinkingLevel.MINIMAL
            )
        )
        assertEquals(
            com.google.firebase.ai.type.ThinkingLevel.MINIMAL,
            FirebaseAIEngine.sanitizeThinkingLevel(
                "gemini-3.5-flash-lite",
                com.google.firebase.ai.type.ThinkingLevel.MINIMAL
            )
        )

        assertTrue(FirebaseAIEngine.isTransientAiFailure(RuntimeException("HTTP 429 resource_exhausted")))
        assertTrue(FirebaseAIEngine.isTransientAiFailure(RuntimeException("503 Service temporarily unavailable")))
        assertTrue(FirebaseAIEngine.isTransientAiFailure(java.net.SocketTimeoutException("Read timed out")))
        assertFalse(FirebaseAIEngine.isTransientAiFailure(RuntimeException("Firebase App Check token is invalid.")))
        assertFalse(FirebaseAIEngine.isTransientAiFailure(RuntimeException("HTTP 403 permission denied")))
        assertFalse(FirebaseAIEngine.isTransientAiFailure(RuntimeException("HTTP 400 invalid argument")))
        assertFalse(FirebaseAIEngine.isTransientAiFailure(RuntimeException("HTTP 404 model not found")))
        assertFalse(FirebaseAIEngine.isTransientAiFailure(kotlinx.coroutines.CancellationException("User cancelled")))
    }

    // TEST 21: StreamingResponseManager propagates stage label, fallback modelName, and usedFallback flag
    @Test
    fun test21_streamingManager_propagatesStageLabelAndFallbackModel() = runTest {
        val fallbackEngine = object : AIEngine {
            override var config: AiModelConfig = AiModelConfig()
            override fun isNetworkAvailable(): Boolean = true
            override fun streamResponse(context: PreparedAiContext): Flow<AiStreamDelta> = flow {
                emit(
                    AiStreamDelta(
                        deltaText = "Hello from fallback",
                        accumulatedText = "Hello from fallback",
                        modelName = "gemini-3.5-flash-lite",
                        usedFallback = true
                    )
                )
            }
            override suspend fun generateText(
                systemInstruction: String,
                prompt: String,
                useUtilityModel: Boolean,
                maxOutputTokens: Int
            ): String = "Fallback"
            override fun updateConfig(newConfig: AiModelConfig) { config = newConfig }
        }
        val ctxMgr = ContextManager(fallbackEngine, normalEngine, gfEngine, memoryManager, imageManager)
        val mgr = StreamingResponseManager(fallbackEngine, ctxMgr, sessionManager)

        val events = mgr.executeStream(
            input = EngineContextInput(
                mode = AiMode.NORMAL,
                ownerId = "guest_fb",
                conversationId = "conv_fb",
                historyMessages = emptyList(),
                userPrompt = "Write Kotlin code to sort a list",
                attachments = emptyList()
            ),
            settings = AppSettings(language = "English"),
            activeTool = PromptTool.CODE_MODE,
            memoryEnabled = false,
            isGuest = true
        ).toList()

        val started = events.filterIsInstance<StreamEvent.Started>().first()
        val delta = events.filterIsInstance<StreamEvent.Delta>().first()
        val completed = events.filterIsInstance<StreamEvent.Completed>().first()

        assertEquals("Analyzing code…", started.stageLabel)
        assertEquals("gemini-3.5-flash-lite", delta.modelName)
        assertTrue(delta.usedFallback)
        assertEquals("gemini-3.5-flash-lite", completed.modelName)
        assertTrue(completed.usedFallback)
    }

    // TEST 22: NormalChatEngine respects adultConfirmed toggle and injects Brain 2.0 adaptive task focus
    @Test
    fun test22_normalAndGfEngines_injectReasoningAnalysisAndHonorAdultToggle() {
        val analysis = ReasoningPipeline.analyze(
            mode = AiMode.NORMAL,
            prompt = "Compare Room vs Firestore architecture for Android",
            historyMessages = emptyList(),
            attachments = emptyList(),
            settings = AppSettings(language = "English"),
            activeTool = null,
            config = AiModelConfig()
        )
        val pgPrompt = normalEngine.buildSystemInstruction(
            settings = AppSettings(language = "English"),
            activeTool = null,
            analysis = analysis,
            adultConfirmed = false
        )
        assertTrue(pgPrompt.contains("PG Mode"))
        assertTrue(pgPrompt.contains("Adaptive task focus"))
        assertTrue(pgPrompt.contains("Never sexualize minors"))
        assertTrue(pgPrompt.contains("Ultra Intelligence Brain 2.0"))

        val adultPrompt = normalEngine.buildSystemInstruction(
            settings = AppSettings(language = "English"),
            activeTool = null,
            analysis = analysis,
            adultConfirmed = true
        )
        assertTrue(adultPrompt.contains("sensual conversation"))
        assertTrue(adultPrompt.contains("consenting adults (18+)"))
    }

    // TEST 23: UnknownException wrappers unwrap real root causes instead of showing generic text
    @Test
    fun test23_unknownExceptionUnwrapsRealRootCause() {
        val networkWrap = RuntimeException(
            "Something unexpected happened.",
            java.net.UnknownHostException("Unable to resolve host generativelanguage.googleapis.com")
        )
        val offlineMapped = FirebaseAIEngine.mapException(networkWrap, "gemini-3.5-flash-lite")
        assertEquals(AiErrorType.OFFLINE, offlineMapped.type)
        assertTrue(offlineMapped.message.contains("UnknownHostException"))

        val authWrap = RuntimeException(
            "Something unexpected happened.",
            IllegalStateException("Firebase App Check token is invalid.")
        )
        val authMapped = FirebaseAIEngine.mapException(authWrap, "gemini-3.5-flash-lite")
        assertEquals(AiErrorType.APP_CHECK_OR_AUTH, authMapped.type)

        val timeoutWrap = RuntimeException(
            "Something unexpected happened.",
            java.net.SocketTimeoutException("Read timed out")
        )
        val timeoutMapped = FirebaseAIEngine.mapException(timeoutWrap, "gemini-3.5-flash-lite")
        assertEquals(AiErrorType.TIMEOUT, timeoutMapped.type)

        val customWrap = RuntimeException(
            "Something unexpected happened.",
            IllegalStateException("Unexpected SSE frame format")
        )
        val customMapped = FirebaseAIEngine.mapException(customWrap, "gemini-3.5-flash-lite")
        assertEquals(AiErrorType.UNKNOWN, customMapped.type)
        assertTrue(customMapped.message.contains("IllegalStateException"))
        assertTrue(customMapped.message.contains("Unexpected SSE frame format"))
        assertFalse(customMapped.message.equals("Something unexpected happened.", ignoreCase = true))
    }

    // TEST 24: isTransientAiFailure inspects full wrapped cause chain
    @Test
    fun test24_isTransientAiFailureUnwrapsCauseChain() {
        val wrappedTimeout = RuntimeException("Something unexpected happened.", java.net.SocketTimeoutException("timed out"))
        val wrappedAppCheck = RuntimeException("Something unexpected happened.", IllegalStateException("App Check attestation failed (403)"))
        assertTrue(FirebaseAIEngine.isTransientAiFailure(wrappedTimeout))
        assertFalse(FirebaseAIEngine.isTransientAiFailure(wrappedAppCheck))
    }

    // TEST 25: ContextManager enforces strict alternating user/model turns for startChat()
    @Test
    fun test25_contextManagerEnforcesStrictTurnAlternation() = runTest {
        val history = listOf(
            ChatMessage("m0", "conv_alt", MessageRole.ASSISTANT, "Orphan greeting"),
            ChatMessage("m1", "conv_alt", MessageRole.USER, "First user msg"),
            ChatMessage("m2", "conv_alt", MessageRole.USER, "Second user msg after error"),
            ChatMessage("m3", "conv_alt", MessageRole.ASSISTANT, "Assistant answer"),
            ChatMessage("m4", "conv_alt", MessageRole.USER, "Trailing unanswered user msg")
        )
        val prepared = contextManager.prepareContext(
            input = EngineContextInput(
                mode = AiMode.NORMAL,
                ownerId = "guest_1",
                conversationId = "conv_alt",
                historyMessages = history,
                userPrompt = "Follow up question",
                attachments = emptyList()
            ),
            settings = AppSettings(),
            activeTool = null,
            memoryEnabled = false
        )
        assertEquals(2, prepared.historyTurns.size)
        assertTrue(prepared.historyTurns[0].isUser)
        assertTrue(prepared.historyTurns[0].text.contains("First user msg"))
        assertTrue(prepared.historyTurns[0].text.contains("Second user msg after error"))
        assertFalse(prepared.historyTurns[1].isUser)
        assertEquals("Assistant answer", prepared.historyTurns[1].text)
    }

    // TEST 26: MemoryManager blocks sensitive info, filters temporary statements, and exports Markdown
    @Test
    fun test26_memoryManagerSensitiveFilterAndExportAndCandidateExtraction() = runTest {
        assertTrue(MemoryManager.containsSensitiveInfo("my password is supersecret"))
        assertTrue(MemoryManager.containsSensitiveInfo("Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.abc"))
        assertTrue(MemoryManager.containsSensitiveInfo("use key AIzaSyAbCdEfGhIjKlMnOpQrStUvWxYz1234"))
        assertFalse(MemoryManager.containsSensitiveInfo("I prefer Kotlin and Jetpack Compose"))

        var threwSensitive = false
        try {
            memoryManager.saveApprovedMemory(AiMode.NORMAL, "guest_sec", "Account", "Password", "my password is 123456")
        } catch (_: IllegalArgumentException) {
            threwSensitive = true
        }
        assertTrue(threwSensitive)

        assertEquals(null, MemoryManager.extractSafeMemoryCandidate("Remember my password is 9999"))
        assertEquals(null, MemoryManager.extractSafeMemoryCandidate("I am tired right now"))
        val candidate = MemoryManager.extractSafeMemoryCandidate("Remember that I prefer Hinglish replies")
        assertTrue(candidate != null)
        assertTrue(candidate!!.value.contains("Hinglish"))

        val saved = memoryManager.saveApprovedMemory(AiMode.GF, "gf_exp", "Preference", "Language", "Hinglish")
        val md = MemoryManager.formatExportMarkdown(AiMode.GF, listOf(saved))
        assertTrue(md.contains("GF Mode Memory Export"))
        assertTrue(md.contains("never mixed across modes"))
        assertTrue(md.contains("Hinglish"))
    }
}


