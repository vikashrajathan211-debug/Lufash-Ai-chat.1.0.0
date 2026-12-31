package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.auth.onGoogleSignInClicked
import com.example.auth.signOutFromGoogle
import com.example.data.remote.configureAppCheck
import com.example.ui.AppScreen
import com.example.ui.MainViewModel
import com.example.ui.components.MigrateGuestDialog
import com.example.ui.screens.ChatHomeScreen
import com.example.ui.screens.GfChatScreen
import com.example.ui.screens.GfProfileSetupScreen
import com.example.ui.screens.LiveVoiceScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.VoiceSettingsScreen
import com.example.ui.screens.WelcomeScreen
import com.example.ui.theme.ChatLufashTheme
import com.example.voice.live.LiveVoiceViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent before any UI, ViewModels, or Firebase calls
        configureAppCheck(this, intent)

        enableEdgeToEdge()

        setContent {
            ChatLufashApp()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        configureAppCheck(this, intent)
    }
}

@Composable
private fun ChatLufashApp(
    viewModel: MainViewModel = viewModel(),
    liveVoiceViewModel: LiveVoiceViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val liveVoiceState by liveVoiceViewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val groupedConversations by viewModel.groupedConversations.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val gfProfile by viewModel.gfProfile.collectAsStateWithLifecycle()
    val gfConversations by viewModel.gfConversations.collectAsStateWithLifecycle()
    val gfMessages by viewModel.gfMessages.collectAsStateWithLifecycle()
    val normalMemoryEnabled by viewModel.normalMemoryEnabled.collectAsStateWithLifecycle()
    val gfMemoryEnabled by viewModel.gfMemoryEnabled.collectAsStateWithLifecycle()
    val normalMemories by viewModel.normalMemories.collectAsStateWithLifecycle()
    val gfMemories by viewModel.gfMemories.collectAsStateWithLifecycle()
    val adultConfirmed by viewModel.gfAdultConfirmed.collectAsStateWithLifecycle()

    val voicePermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        liveVoiceViewModel.refreshPermissionsAndRoutes()
    }
    val requestVoicePermissions: () -> Unit = {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.RECORD_AUDIO)
        }
        voicePermissionsLauncher.launch(perms)
    }

    val triggerGoogleSignIn: () -> Unit = {
        viewModel.setSigningIn(true)
        onGoogleSignInClicked(
            context = context,
            credentialManager = credentialManager,
            scope = scope,
            onAuthSuccess = {
                viewModel.setSigningIn(false)
            },
            onAuthError = { errorMsg ->
                viewModel.setAuthError(errorMsg)
            },
            onAuthCancelled = {
                viewModel.setSigningIn(false)
            }
        )
    }

    val triggerSignOut: () -> Unit = {
        signOutFromGoogle(
            credentialManager = credentialManager,
            scope = scope,
            onComplete = {
                viewModel.handleSignOutComplete()
            }
        )
    }

    val activeConversationTitle = remember(conversations, uiState.activeConversationId) {
        conversations.firstOrNull { it.id == uiState.activeConversationId }?.title
    }

    ChatLufashTheme(themeMode = settings.themeMode) {
        when (uiState.currentScreen) {
            AppScreen.WELCOME -> {
                WelcomeScreen(
                    isSigningIn = uiState.isSigningIn,
                    authError = uiState.authError,
                    onContinueWithGoogle = triggerGoogleSignIn,
                    onContinueAsGuest = { viewModel.continueAsGuest() },
                    onClearError = { viewModel.setAuthError(null) }
                )
            }

            AppScreen.HOME -> {
                ChatHomeScreen(
                    session = uiState.session,
                    settings = settings,
                    groupedConversations = groupedConversations,
                    activeConversationId = uiState.activeConversationId,
                    activeConversationTitle = activeConversationTitle,
                    messages = messages,
                    composerText = uiState.composerText,
                    pendingAttachments = uiState.pendingAttachments,
                    activeTool = uiState.activeTool,
                    isStreaming = uiState.isStreaming,
                    errorMessage = uiState.errorMessage,
                    voiceState = voiceState,
                    showVoiceOverlay = uiState.showVoiceOverlay,
                    searchQuery = uiState.searchQuery,
                    onSearchQueryChange = viewModel::updateSearchQuery,
                    onComposerTextChange = viewModel::updateComposerText,
                    onAddAttachment = viewModel::addAttachment,
                    onRemoveAttachment = viewModel::removeAttachment,
                    onSelectTool = viewModel::selectTool,
                    onSendMessage = { viewModel.sendMessage(fromVoiceMode = false) },
                    onSendQuickPrompt = viewModel::sendQuickPrompt,
                    onStopGenerating = viewModel::stopGenerating,
                    onRegenerateMessage = viewModel::regenerateMessage,
                    onNewChat = viewModel::startNewChat,
                    onSelectConversation = viewModel::selectConversation,
                    onRenameConversation = viewModel::renameConversation,
                    onTogglePinConversation = viewModel::togglePinConversation,
                    onDeleteConversation = viewModel::deleteConversation,
                    onOpenSettings = viewModel::openSettings,
                    onSignInClick = triggerGoogleSignIn,
                    onClearError = viewModel::clearError,
                    onStartVoiceDictation = viewModel::startVoiceDictation,
                    onOpenVoiceMode = viewModel::openVoiceMode,
                    onCloseVoiceMode = viewModel::closeVoiceMode,
                    onToggleVoiceListen = viewModel::toggleVoiceModeListen,
                    onSpeakMessage = viewModel::speakMessage,
                    onStopVoicePlayback = viewModel::stopVoicePlayback,
                    onExportActiveChat = viewModel::shareActiveChat,
                    gfProfile = gfProfile,
                    onOpenGfMode = viewModel::openGfMode,
                    onContinueMessage = viewModel::continueMessage,
                    onEditAndResendMessage = viewModel::editAndResendMessage,
                    streamingStageLabel = uiState.streamingStageLabel,
                    onPauseVoicePlayback = viewModel::pauseVoicePlayback,
                    onResumeVoicePlayback = viewModel::resumeVoicePlayback,
                    onReplayVoicePlayback = viewModel::replayVoicePlayback,
                    onOpenLiveVoice = { viewModel.openLiveVoice(fromGf = false) }
                )
            }

            AppScreen.GF_SETUP -> {
                GfProfileSetupScreen(
                    existingProfile = if (uiState.gfEditingFromChat) gfProfile else null,
                    isSaving = uiState.isSavingGfProfile,
                    saveError = uiState.gfSaveError,
                    onBack = viewModel::closeGfSetup,
                    onCreateProfile = viewModel::saveGfProfile
                )
            }

            AppScreen.GF_CHAT -> {
                val activeGf = gfProfile
                if (activeGf == null) {
                    GfProfileSetupScreen(
                        existingProfile = null,
                        isSaving = uiState.isSavingGfProfile,
                        saveError = uiState.gfSaveError,
                        onBack = viewModel::closeGfSetup,
                        onCreateProfile = viewModel::saveGfProfile
                    )
                } else {
                    GfChatScreen(
                        gfProfile = activeGf,
                        gfConversations = gfConversations,
                        activeGfConversationId = uiState.activeGfConversationId,
                        messages = gfMessages,
                        composerText = uiState.gfComposerText,
                        pendingAttachments = uiState.gfPendingAttachments,
                        activeTool = uiState.gfActiveTool,
                        isStreaming = uiState.gfIsStreaming,
                        errorMessage = uiState.gfErrorMessage,
                        voiceState = voiceState,
                        showVoiceOverlay = uiState.gfShowVoiceOverlay,
                        onBackToNormalChat = viewModel::backFromGfChatToNormal,
                        onEditProfile = viewModel::openGfProfileEdit,
                        onNewGfChat = viewModel::startNewGfChat,
                        onSelectGfConversation = viewModel::selectGfConversation,
                        onDeleteGfConversation = viewModel::deleteGfConversation,
                        onComposerTextChange = viewModel::updateGfComposerText,
                        onAddAttachment = viewModel::addGfAttachment,
                        onRemoveAttachment = viewModel::removeGfAttachment,
                        onSelectTool = viewModel::selectGfTool,
                        onSendMessage = { viewModel.sendGfMessage(fromVoiceMode = false) },
                        onSendQuickPrompt = viewModel::sendGfQuickPrompt,
                        onStopGenerating = viewModel::stopGfGenerating,
                        onRegenerateMessage = viewModel::regenerateGfMessage,
                        onClearError = viewModel::clearGfError,
                        onStartVoiceDictation = viewModel::startGfVoiceDictation,
                        onOpenVoiceMode = viewModel::openGfVoiceMode,
                        onCloseVoiceMode = viewModel::closeGfVoiceMode,
                        onToggleVoiceListen = viewModel::toggleGfVoiceModeListen,
                        onSpeakMessage = viewModel::speakMessage,
                        onStopVoicePlayback = viewModel::stopVoicePlayback,
                        onContinueMessage = viewModel::continueGfMessage,
                        onEditAndResendMessage = viewModel::editAndResendGfMessage,
                        streamingStageLabel = uiState.gfStreamingStageLabel,
                        showAdultConfirmDialog = uiState.showGfAdultConfirmDialog,
                        onConfirmAdultAge = viewModel::confirmGfAdultAge,
                        onDeclineAdultAge = viewModel::declineGfAdultAge,
                        onPauseVoicePlayback = viewModel::pauseVoicePlayback,
                        onResumeVoicePlayback = viewModel::resumeVoicePlayback,
                        onReplayVoicePlayback = viewModel::replayVoicePlayback,
                        onOpenMemorySettings = viewModel::openSettings,
                        onOpenLiveVoice = { viewModel.openLiveVoice(fromGf = true) }
                    )
                }
            }

            AppScreen.SETTINGS -> {
                SettingsScreen(
                    session = uiState.session,
                    settings = settings,
                    conversationCount = conversations.size,
                    pendingGuestMigrationCount = uiState.pendingGuestMigrationCount,
                    onBack = viewModel::closeSettings,
                    onThemeChange = viewModel::updateThemeMode,
                    onLanguageChange = viewModel::updateLanguage,
                    onPersonalizationSave = viewModel::updatePersonalization,
                    onHistoryToggle = viewModel::updateChatHistoryEnabled,
                    onVoiceOutputToggle = viewModel::updateVoiceOutputEnabled,
                    onVoiceAutoSpeakToggle = viewModel::updateVoiceAutoSpeak,
                    onSpeechRateChange = viewModel::updateSpeechRate,
                    onVoicePitchChange = viewModel::updateVoicePitch,
                    onPreferFemaleVoiceToggle = viewModel::updatePreferFemaleVoice,
                    onUseDeviceTtsToggle = viewModel::updateUseDeviceTts,
                    onSelectDeviceVoice = viewModel::updateSelectedDeviceVoice,
                    onRefreshDeviceVoices = viewModel::refreshDeviceVoices,
                    onExportAllChats = viewModel::shareAllChats,
                    onDeleteAllChats = viewModel::deleteAllChats,
                    onMigrateGuestChats = viewModel::migrateGuestChatsToAccount,
                    onSignInClick = triggerGoogleSignIn,
                    onSignOutClick = triggerSignOut,
                    normalMemoryEnabled = normalMemoryEnabled,
                    gfMemoryEnabled = gfMemoryEnabled,
                    normalMemories = normalMemories,
                    gfMemories = gfMemories,
                    activeModelName = uiState.activeModelName,
                    usageSnapshot = uiState.usageSnapshot,
                    onNormalMemoryToggle = viewModel::updateNormalMemoryEnabled,
                    onGfMemoryToggle = viewModel::updateGfMemoryEnabled,
                    onAddMemory = viewModel::saveMemory,
                    onUpdateMemory = viewModel::updateMemory,
                    onDeleteMemory = viewModel::deleteMemory,
                    onClearMemories = viewModel::clearMemories,
                    onExportMemories = viewModel::shareMemories,
                    adultConfirmed = adultConfirmed,
                    onAdultConfirmedChange = viewModel::updateAdultConfirmed,
                    gfProfileName = gfProfile?.name,
                    onEditGfProfile = viewModel::openGfProfileEditFromSettings,
                    voiceState = voiceState,
                    onTestVoice = viewModel::testVoicePlayback,
                    onStopVoice = viewModel::stopVoicePlayback,
                    onReplayVoice = viewModel::replayVoicePlayback,
                    onOpenLiveVoiceSettings = { viewModel.openVoiceSettings(AppScreen.SETTINGS) }
                )
            }

            AppScreen.LIVE_VOICE -> {
                LiveVoiceScreen(
                    uiState = liveVoiceState,
                    modeLabel = if (uiState.liveVoiceFromGf && gfProfile != null) {
                        "GF Mode · ${gfProfile?.name.orEmpty()}"
                    } else {
                        "Normal Chat"
                    },
                    onStartConversation = {
                        val instructions = viewModel.buildLiveVoiceInstructions(uiState.liveVoiceFromGf)
                        liveVoiceViewModel.startLiveConversation(instructions)
                    },
                    onEndConversation = liveVoiceViewModel::endConversation,
                    onToggleMute = liveVoiceViewModel::toggleMute,
                    onInterrupt = liveVoiceViewModel::interruptResponse,
                    onRetry = liveVoiceViewModel::retryConversation,
                    onSelectAudioRoute = liveVoiceViewModel::selectAudioRoute,
                    onRequestMicPermission = requestVoicePermissions,
                    onOpenVoiceSettings = { viewModel.openVoiceSettings(AppScreen.LIVE_VOICE) },
                    onBack = viewModel::closeLiveVoice
                )
            }

            AppScreen.VOICE_SETTINGS -> {
                VoiceSettingsScreen(
                    uiState = liveVoiceState,
                    onBack = {
                        liveVoiceViewModel.stopPreview()
                        viewModel.closeVoiceSettings()
                    },
                    onSelectVoice = liveVoiceViewModel::selectVoice,
                    onPreviewVoice = liveVoiceViewModel::previewVoice,
                    onSelectLanguage = liveVoiceViewModel::selectLanguage,
                    onToggleCaptions = liveVoiceViewModel::setCaptionsEnabled,
                    onSelectAudioRoute = liveVoiceViewModel::selectAudioRoute,
                    onRequestMicPermission = requestVoicePermissions
                )
            }
        }

        if (uiState.showMigrateDialog && uiState.pendingGuestMigrationCount > 0) {
            MigrateGuestDialog(
                guestChatCount = uiState.pendingGuestMigrationCount,
                isMigrating = uiState.isMigrating,
                onMigrate = viewModel::migrateGuestChatsToAccount,
                onKeepSeparate = viewModel::dismissMigrateDialog
            )
        }
    }
}
