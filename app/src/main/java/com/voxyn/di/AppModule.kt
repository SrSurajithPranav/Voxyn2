package com.voxyn.di

import com.voxyn.BuildConfig
import com.voxyn.ai.ClaudeGeneralProvider
import com.voxyn.ai.ClaudeIntentResolver
import com.voxyn.ai.HybridGeneralResolver
import com.voxyn.ai.LocalKnowledgeProvider
import com.voxyn.ai.LocalLlmProvider
import com.voxyn.ai.LocalModelManager
import com.voxyn.ai.WorldTimeProvider
import com.voxyn.apps.AppCatalog
import com.voxyn.communication.AndroidContactStore
import com.voxyn.communication.CommunicationPolicy
import com.voxyn.communication.ContactResolver
import com.voxyn.communication.ContactStore
import com.voxyn.communication.MessageComposer
import com.voxyn.engine.VoxynEngine
import com.voxyn.execution.AppLaunchResolver
import com.voxyn.execution.CapabilityRegistry
import com.voxyn.execution.ExecutionController
import com.voxyn.execution.capabilities.AccessibilityCapability
import com.voxyn.execution.capabilities.AppCapability
import com.voxyn.execution.capabilities.CameraCapability
import com.voxyn.execution.capabilities.ClockCapability
import com.voxyn.execution.capabilities.CommunicationCapability
import com.voxyn.execution.capabilities.MediaCapability
import com.voxyn.execution.capabilities.ModeCapability
import com.voxyn.execution.capabilities.NavigationCapability
import com.voxyn.execution.capabilities.SystemCapability
import com.voxyn.intent.IntentRouter
import com.voxyn.memory.MemoryRepository
import com.voxyn.mode.ModeEngine
import com.voxyn.overlay.IslandSurfaceStore
import com.voxyn.overlay.IslandTodoRepository
import com.voxyn.overlay.IslandMediaRepository
import com.voxyn.overlay.IslandActivityRepository
import com.voxyn.overlay.AndroidIslandActivityAlarmScheduler
import com.voxyn.pet.PetPreferencesRepository
import com.voxyn.pet.PetSoundManager
import com.voxyn.pet.PetStateBridge
import android.animation.ValueAnimator
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.voxyn.perception.AppNameResolver
import com.voxyn.perception.ContextEngine
import com.voxyn.perception.SpeechNormalizer
import com.voxyn.router.RequestRouter
import com.voxyn.ui.VoxynViewModel
import com.voxyn.security.CommandVerificationGate
import com.voxyn.security.SpeakerProfileRepository
import com.voxyn.security.SpeakerVerifier
import com.voxyn.voice.ConversationSession
import com.voxyn.voice.ParakeetModelManager
import com.voxyn.voice.SpeechRecognizerEngineProvider
import com.voxyn.voice.TextToSpeechManager
import com.voxyn.voice.VoiceDiagnosticsManager
import com.voxyn.voice.VoiceSessionCoordinator
import com.voxyn.voice.VoskModelProvider
import com.voxyn.web.DuckDuckGoSearchProvider
import com.voxyn.web.NewsSearchProvider
import com.voxyn.web.OpenMeteoWeatherProvider
import com.voxyn.web.OsmDistanceProvider
import com.voxyn.web.WikipediaSearchProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.viewmodel.dsl.viewModel
import org.koin.dsl.module
import org.koin.core.qualifier.named

val appModule = module {

    // ─── Foundation ─────────────────────────────────────────────────────────────
    single { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
    single(named("islandPreferences")) { PreferenceDataStoreFactory.create(scope = get(), produceFile = { androidContext().preferencesDataStoreFile("voxyn_island") }) }
    single { IslandSurfaceStore(get(named("islandPreferences")), get()) }
    single(named("islandTodosPreferences")) { PreferenceDataStoreFactory.create(scope = get(), produceFile = { androidContext().preferencesDataStoreFile("voxyn_island_todos") }) }
    single { IslandTodoRepository(get(named("islandTodosPreferences")), get()) }
    single { IslandMediaRepository() }
    single(named("islandActivityPreferences")) { PreferenceDataStoreFactory.create(scope = get(), produceFile = { androidContext().preferencesDataStoreFile("voxyn_island_activities") }) }
    single { IslandActivityRepository(get(named("islandActivityPreferences")), get(), AndroidIslandActivityAlarmScheduler(androidContext())) }
    single(named("petPreferences")) { PreferenceDataStoreFactory.create(scope = get(), produceFile = { androidContext().preferencesDataStoreFile("voxyn_pet") }) }
    single { PetPreferencesRepository(get(named("petPreferences")), get()) }
    single { PetSoundManager(androidContext(), get()) }
    single {
        PetStateBridge(
            surfaceStore = get(),
            mediaRepository = get(),
            activityRepository = get(),
            preferencesRepository = get(),
            scope = get(),
            context = androidContext(),
            systemReduceMotionProvider = { !ValueAnimator.areAnimatorsEnabled() }
        )
    }
    single { MemoryRepository(androidContext()) }
    single {
        com.voxyn.memory.LearnedCommandStore(
            storageFile = java.io.File(androidContext().filesDir, "voxyn_learned_commands.json")
        )
    }
    single { ContextEngine(androidContext()) }

    // ─── Security & Speaker Verification ─────────────────────────────────────────
    single { com.voxyn.security.SecureKeyStore(androidContext()) }
    single { SpeakerProfileRepository(androidContext()) }
    single { SpeakerVerifier(get()) }
    single { CommandVerificationGate(get(), get()) }
    single { com.voxyn.security.VoiceEnrollmentManager(androidContext(), get(), get()) }

    // ─── Communication & Messaging ─────────────────────────────────────────────
    single<ContactStore> { AndroidContactStore(androidContext().contentResolver) }
    single {
        val repo = get<MemoryRepository>()
        get<CoroutineScope>().launch(Dispatchers.IO) {
            repo.getContactAliases()
        }
        ContactResolver(
            store = get(),
            aliasProvider = { repo.cachedContactAliases() }
        )
    }
    single { CommunicationPolicy(androidContext()) }
    single { MessageComposer(androidContext(), get()) }

    // ─── Voice & TTS ───────────────────────────────────────────────────────────
    single { VoiceDiagnosticsManager(tempDir = java.io.File(androidContext().cacheDir, "voxyn_diagnostics")) }
    single { VoiceSessionCoordinator(get(), get()) }
    single { TextToSpeechManager(androidContext(), get()) }
    single { ConversationSession() }
    single { VoskModelProvider(androidContext()) }
    single { ParakeetModelManager(androidContext()) }
    single { SpeechRecognizerEngineProvider(androidContext(), get(), get(), get()) }

    // ─── Perception & Routing ───────────────────────────────────────────────────
    single { SpeechNormalizer(get()) }
    single { RequestRouter() }

    // ─── Web / Current Information ─────────────────────────────────────────────
    single { WikipediaSearchProvider() }
    single { NewsSearchProvider() }
    single { DuckDuckGoSearchProvider() }
    single<com.voxyn.web.WeatherProvider> { OpenMeteoWeatherProvider() }
    single<com.voxyn.web.DistanceProvider> { OsmDistanceProvider() }

    // ─── AI / Knowledge / Current Information ───────────────────────────────────
    single { WorldTimeProvider() }
    single { LocalKnowledgeProvider() }
    single { LocalModelManager(androidContext()) }
    single<com.voxyn.ai.AiProvider> { LocalLlmProvider(androidContext(), get()) }

    // ─── Hybrid general intelligence: local → web → cloud (fallback chain) ──────
    single<com.voxyn.ai.GeneralQueryResolver> {
        val secureKeys = get<com.voxyn.security.SecureKeyStore>()
        val cloudProviders = buildList<com.voxyn.ai.AiProvider> {
            secureKeys.getKey(com.voxyn.security.SecureKeyStore.PROVIDER_GROQ)
                ?.let { add(com.voxyn.ai.OpenAiCompatibleProvider.groq(it)) }
            secureKeys.getKey(com.voxyn.security.SecureKeyStore.PROVIDER_OPENROUTER)
                ?.let { add(com.voxyn.ai.OpenAiCompatibleProvider.openRouter(it)) }
            secureKeys.getKey(com.voxyn.security.SecureKeyStore.PROVIDER_GEMINI)
                ?.let { add(com.voxyn.ai.OpenAiCompatibleProvider.gemini(it)) }
            (secureKeys.getKey(com.voxyn.security.SecureKeyStore.PROVIDER_CLAUDE)
                ?: BuildConfig.CLAUDE_API_KEY.takeIf { it.isNotBlank() })
                ?.let { add(ClaudeGeneralProvider(it)) }
            secureKeys.getKey(com.voxyn.security.SecureKeyStore.PROVIDER_OPENAI)
                ?.let { add(com.voxyn.ai.OpenAiCompatibleProvider.openAi(it)) }
        }
        val cloudChain = cloudProviders.takeIf { it.isNotEmpty() }?.let {
            com.voxyn.ai.ProviderFallbackChain(it)
        }
        HybridGeneralResolver(
            localLlm        = get(),
            localKnowledge  = get(),
            worldTime       = get(),
            wikipedia       = get(),
            news            = get(),
            duckDuckGo      = get(),
            weather         = get(),
            distance        = get(),
            session         = get(),
            cloud           = cloudChain
        )
    }

    // ─── Intent ────────────────────────────────────────────────────────────────
    single { IntentRouter() }

    // ─── Mode ──────────────────────────────────────────────────────────────────
    single { ModeEngine(androidContext(), get()) }

    // ─── Application Resolver ──────────────────────────────────────────────────
    single { AppCatalog(androidContext()) }
    single<AppNameResolver> { get<AppCatalog>() }
    single { AppLaunchResolver(androidContext(), get()) }

    // ─── Capabilities ──────────────────────────────────────────────────────────
    single { com.voxyn.vision.ScreenVisionAnalyzer(get()) }
    single { SystemCapability(androidContext()) }
    single { AppCapability(androidContext(), get()) }
    single { CommunicationCapability(androidContext(), get(), get()) }
    single { MediaCapability(androidContext()) }
    single { ClockCapability(androidContext()) }
    single { NavigationCapability(androidContext(), get()) }
    single { AccessibilityCapability(androidContext(), get()) }
    single { ModeCapability(get()) }
    single { CameraCapability(androidContext()) }
    single {
        com.voxyn.execution.PilotAgentEngine(
            context = androidContext(),
            appLaunchResolver = get(),
            plannerProviderFactory = {
                val secureKeys = get<com.voxyn.security.SecureKeyStore>()
                val providers = buildList<com.voxyn.ai.AiProvider> {
                    secureKeys.getKey(com.voxyn.security.SecureKeyStore.PROVIDER_GROQ)
                        ?.let { add(com.voxyn.ai.OpenAiCompatibleProvider.groq(it)) }
                    secureKeys.getKey(com.voxyn.security.SecureKeyStore.PROVIDER_OPENROUTER)
                        ?.let { add(com.voxyn.ai.OpenAiCompatibleProvider.openRouter(it)) }
                    secureKeys.getKey(com.voxyn.security.SecureKeyStore.PROVIDER_GEMINI)
                        ?.let { add(com.voxyn.ai.OpenAiCompatibleProvider.gemini(it)) }
                    (secureKeys.getKey(com.voxyn.security.SecureKeyStore.PROVIDER_CLAUDE)
                        ?: BuildConfig.CLAUDE_API_KEY.takeIf { it.isNotBlank() })
                        ?.let { add(ClaudeGeneralProvider(it)) }
                    secureKeys.getKey(com.voxyn.security.SecureKeyStore.PROVIDER_OPENAI)
                        ?.let { add(com.voxyn.ai.OpenAiCompatibleProvider.openAi(it)) }
                    // Offline fallback if no cloud key is configured
                    add(get<com.voxyn.ai.AiProvider>())
                }
                providers.takeIf { it.isNotEmpty() }?.let { com.voxyn.ai.ProviderFallbackChain(it) }
            },
            islandSurfaceStore = get()
        )
    }
    single { com.voxyn.execution.capabilities.PilotCapability(get()) }

    single {
        CapabilityRegistry(
            listOf(
                get<SystemCapability>(),
                get<AppCapability>(),
                get<CommunicationCapability>(),
                get<MediaCapability>(),
                get<ClockCapability>(),
                get<NavigationCapability>(),
                get<AccessibilityCapability>(),
                get<ModeCapability>(),
                get<CameraCapability>(),
                get<com.voxyn.execution.capabilities.PilotCapability>()
            )
        )
    }

    // ─── Execution ─────────────────────────────────────────────────────────────
    single { ExecutionController(get()) }

    // ─── Engine ────────────────────────────────────────────────────────────────
    single {
        VoxynEngine(
            scope          = get(),
            context        = androidContext(),
            memory         = get(),
            intentRouter   = get(),
            executor       = get(),
            tts            = get(),
            conversationSession = get(),
            speechNormalizer = get(),
            requestRouter    = get(),
            worldTimeProvider = get(),
            generalQuery     = get(),
            localKnowledge   = get(),
            claudeResolver = (get<com.voxyn.security.SecureKeyStore>().getKey(com.voxyn.security.SecureKeyStore.PROVIDER_CLAUDE)
                ?: BuildConfig.CLAUDE_API_KEY.takeIf { it.isNotBlank() })?.let { ClaudeIntentResolver(it) },
            modeEngine     = get(),
            contactResolver = get(),
            islandSurfaceStore = get(),
            learnedCommands = get(),
            contextEngine = get(),
            todoRepository = get(),
            activityRepository = get(),
            weatherProvider = get(),
            newsProvider = get(),
            pilotAgent = get(),
            petPreferencesRepository = get()
        )
    }

    // ─── Ecosystem (VoiceServer, Mesh, Capability SDK Health) ─────────────────
    single<com.voxyn.voice.ExternalVoiceServerClient> {
        val prefs = get<MemoryRepository>()
        var cachedUrl = "http://127.0.0.1:8880"
        get<CoroutineScope>().launch(Dispatchers.IO) {
            prefs.getPreference("voice_server_url")?.takeIf { it.isNotBlank() }?.let { cachedUrl = it }
        }
        com.voxyn.voice.HttpVoiceServerClient(baseUrlProvider = { cachedUrl })
    }
    single<com.voxyn.mesh.OfflineMeshTransport> {
        com.voxyn.mesh.LanNsdMeshTransport(
            context = androidContext(),
            localPeerId = android.os.Build.MODEL.replace(Regex("[^A-Za-z0-9]"), "").ifBlank { "voxyn" },
            localDisplayName = "VOXYN ${android.os.Build.MODEL}"
        )
    }

    // ─── UI ────────────────────────────────────────────────────────────────────
    viewModel {
        VoxynViewModel(
            engine = get(),
            localModelManager = get(),
            parakeetModelManager = get(),
            tts = get(),
            diagnostics = get(),
            speakerRepo = get(),
            enrollmentManager = get(),
            secureKeyStore = get(),
            memoryRepository = get(),
            learnedCommandStore = get(),
            screenVisionAnalyzer = get(),
            capabilityRegistry = get()
        )
    }
}
