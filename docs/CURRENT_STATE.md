# VOXYN Current State

Version: 1.2

Status: Living Document

Owner: VOXYN Core

Related Documents:
- 00_PROJECT_OVERVIEW.md
- 01_ARCHITECTURE.md
- 02_CODING_RULES.md
- 04_DECISIONS.md
- 05_PHASE_ROADMAP.md

---

# Purpose

This document describes the CURRENT implementation state of VOXYN.

Unlike the Architecture document, this file changes frequently.

Whenever a milestone is completed, updated, or refactored,
this document must be updated.

This file is the primary source of truth for:

- Current implementation
- Existing modules
- Work in progress
- Known issues
- Current priorities
- Technical debt

Every developer and AI assistant must read this document before making changes.

---

# Project Status

Project Name

VOXYN

Current Version

Alpha (Reliability Hardening)

Development Stage

Feature-rich prototype; end-to-end reliability work remains active

Target Device

OnePlus CPH2707 (Android SDK 36)

Language

Kotlin

Minimum Android

Android 8 (API 26)

Target SDK

Android 14 (API 34)

Architecture Status

Pure Modular Capability Architecture + Immutable 10-Stage Pipeline

Pipeline Status

Frozen

---

# Vision Status

Goal:

Build an always-on Android AI Operating System capable of:

- Understanding user intent
- Planning actions
- Executing Android capabilities
- Learning responsibly
- Working online and offline
- Acting proactively
- Remaining privacy-first

Current Progress

Implemented capability breadth is substantial; the reliability milestone is not complete until end-to-end tests pass. Documentation claims of full verification and completion are superseded by the current findings below.
- **Complete CapabilityRegistry Migration**: `ExecutionController` purely delegates all actions through DI-injected `Capability` singletons.
- **9 Modular Capabilities**:
  1. `SystemCapability` (Wi-Fi, Bluetooth, Flashlight, Volume, Modes, Brightness, Airplane, Battery, Lock, Screenshot)
  2. `AppCapability` (App resolution, launcher activities, WebAPKs/PWAs)
  3. `CommunicationCapability` (Phone calls, WhatsApp compose prefilled, SMS auto-send with confirmation)
  4. `MediaCapability` (Play, Pause, Next, Prev tracks)
  5. `ClockCapability` (Alarms, Timers)
  6. `NavigationCapability` (Google Maps & geo navigation)
  7. `AccessibilityCapability` (On-screen messaging, likes, scroll up/down, go back/home, notifications)
  8. `ModeCapability` (Driving, Workout, Study, Sleep, Meeting, Morning)
  9. `CameraCapability` (Photo capture, timed photo capture, video recording)
- **TTS Utterance Tracking & Mic Collision Prevention**: `TextToSpeechManager` implements `UtteranceProgressListener`, `speak(text, onComplete)`, and `speakAndWait(text)` with `isSpeaking()` locking to guarantee clean single-speaker sequencing without microphone deadlocks.
- **Speech Robustness & Rhotacism Normalization**: `SpeechNormalizer` utilizes structured phonetic rules for ChatGPT ("chat gpt", "chat jeep tee", "chat gp tea"), X/Twitter, WhatsApp ("whats app", "what sap", "wasapp"), YouTube ("you do", "your job", "u tube"), Instagram ("insta"), and HungerBox ("hunger books", "hungry box").
- **Confidence-Scored App Resolution**: `AppCatalog` and `AppLaunchResolver` enforce confidence thresholds (`MIN_MATCH_CONFIDENCE = 60`, `MIN_SUGGESTION_CONFIDENCE = 50`) and present disambiguation prompts (*"Did you mean X?"*) instead of blindly opening incorrect applications.
- **Multi-Turn Referents & OSRM Distance Comparisons**: `ConversationSession` and `HybridGeneralResolver` maintain referents across conversational turns and calculate multi-city / comparative distance queries.
- **Persistent Explicit Memory**: `MemoryRepository` supports saving, keyword recall, and forgetting explicit notes isolated from user preferences and action trust scores.
- **Capability-level verifiers** exist; engine integration and individual action coverage are still being hardened.
- **Test/build status**: reliability changes are in progress; do not treat prior completion claims as current validation.

---

# Immutable Components

The following components are considered architecturally frozen.

They should not be redesigned without an ADR.

✓ Pipeline

INPUT

↓

PERCEPTION

↓

INTENT

↓

CONFIDENCE

↓

RISK

↓

DECISION

↓

PLAN

↓

EXECUTE

↓

VERIFY

↓

LEARN

✓ Planner concept

✓ Context model

✓ Memory model

✓ Mode Engine concept

✓ Capability architecture direction

---

# Current Architecture

Current implementation consists of:

Voice Input (continuous foreground listening; Parakeet STT / Vosk command STT fallback; no wake phrase)

↓

Perception (SpeechNormalizer)

↓

Intent Router (IntentRouter + RequestRouter)

↓

Confidence Evaluation

↓

Risk Analysis

↓

Decision Engine

↓

Planner

↓

Execution (ExecutionController + CapabilityRegistry)

↓

Verification (VerificationEngine)

↓

Learning (LearningEngine + MemoryRepository)

Architecture remains aligned with
01_ARCHITECTURE.md.

---

# Existing Modules

Current modules include:

- Voice (`VoiceInputService`, `TextToSpeechManager`, `SpeechNormalizer`, `SherpaParakeetRecognizer`, `VoskCommandRecognizer`)
- Accessibility (`VoxynAccessibilityService`, `AccessibilityCapability`)
- Communication (`ContactResolver`, `MessageComposer`, `CommunicationCapability`)
- Execution (`ExecutionController`, `CapabilityRegistry`, 9 modular capabilities)
- Intent (`IntentRouter`, `RequestRouter`)
- Overlay (`OverlayService`, `DynamicIsland`)
- Modes (`ModeEngine`, `ModeCapability`)
- Memory (`MemoryRepository`, `ConversationSession`)
- Context (`ContextEngine`)
- AI Providers (`HybridGeneralResolver`, `OsmDistanceProvider`, `DuckDuckGoSearchProvider`, `WikipediaSearchProvider`, `OpenMeteoWeatherProvider`, `WorldTimeProvider`, `NewsSearchProvider`, `LocalKnowledgeProvider`)
- Logging (`VoxynLogger`)
- Dependency Injection (`AppModule` via Koin)

---

# Completed Features

✓ Two-stage continuous voice-listening foreground service (lightweight Vosk standby wake detection for `"Hey VOXYN"` → Parakeet INT8 active command listening, pause/resume from HUD or `"turn off"`)
✓ Parakeet multi-segment VAD utterance aggregation with live interim `onPartial` transcripts and exponential cooldown recovery (`30s..300s`)
✓ Single-owner HAL hardware audio effects (`AEC`/`NS`/`AGC`) via `onAudioSessionReady`
✓ Utterance-tracked Text-to-Speech (TTS) with `SelfEchoGuard` and optional `HttpVoiceServerClient` (localhost Piper/Kokoro/VoiceStudio WAV synthesis)
✓ Context-scoped speech normalizer with rhotacism & phonetic alias rules
✓ Full-frame DFT (`step = 1`) 32-dim MFCC SpeakerVerifier v2 with legacy v1 re-enrollment alerts
✓ CapabilityRegistry + `CapabilityValidator` SDK checks with 10 hardened capabilities (real post-condition verification for volume, torch, brightness, battery saver, location, airplane mode, foreground packages, and OSM leg distances)
✓ Resumable multi-turn `PilotAgentEngine` (`PausedPilotSession` + unified confirmation + offline deterministic step fallback + live Island step telemetry)
✓ Multimodal `ScreenVisionAnalyzer` backed by free-tier BYOK `GeminiVisionProvider`, API 30+ Accessibility screenshots (banking/UPI excluded), redacted text fallback, and image `ACTION_SEND` share analysis
✓ Persisted `LearnedCommandStore`, `ContextualMemoryExtractor` (privacy toggle), `MemoryPrivacyDialog` UI, spoken contact alias learning, `MorningBriefingBuilder` + `StudyScheduleHelper`, and multi-source web synthesis
✓ Adaptive Dynamic Island HUD with editable transcripts, clickable web source/freshness cards, live confirmation countdowns, real `NetworkCallback` sync, and persisted Pet companion XP/streaks
✓ Clean-room `LanNsdMeshTransport` (`_voxyn._tcp.` AES-GCM encrypted LAN peer relay) and opt-in `GestureListenerService` (`SensorManager` shake-to-wake / flip-face-down standby)

---

# Known Limitations

Current implementation does not yet support:

1. **WhatsApp auto-send without user interaction**: WhatsApp has no public background sending API without Accessibility UI automation. VOXYN safely opens the WhatsApp conversation pre-filled (and can assist step-by-step via interactive Pilot approval) while SMS supports confirmed automated dispatch in the `powerUser` flavor (`playSafe` flavor uses compose handoff).
2. **WhatsApp group background dispatch**: Group messaging is routed cleanly as an explicit unsupported seam due to public platform constraints.
3. **Initial Offline Model Download**: On a clean installation with no local backup in `/Download/VoxynAI/`, VOXYN downloads ~1.2 GB of INT8 models (Parakeet ASR + Gemma LLM) before fully offline neural execution; subsequent installs restore automatically.
4. **Dedicated background camera capture**: Android 14+ restricts while-in-use camera access from background services. VOXYN uses a visible system-camera handoff and reports it honestly as `Unverified`.
5. **Android 14+ Post-Reboot FGS Start**: Android 14+ (including Android 16 / OnePlus Nord 5) forbids launching a `microphone` foreground service directly from `BOOT_COMPLETED`. `BootReceiver` posts a tap-to-resume notification on API 34+.
6. **Hardware Biometric Speaker Verification & Cross-Device Mesh**: Speaker verification uses custom 32-dim MFCC v2 cosine similarity (not yet a neural anti-spoof embedding model like WeSpeaker) and should be treated as an auxiliary safety signal alongside explicit approvals; `LanNsdMeshTransport` requires both peers on the same Wi-Fi/hotspot LAN (`_voxyn._tcp.`).
7. **Workspace SDK Level**: `compileSdk`/`targetSdk` is 34 (matching the CI and workspace SDK 34 toolchain) while preserving runtime Android 16 / SDK 36 compatibility.

---

# Stabilization Update — December 2026 (Batch 1: P0/P1 Voice Reliability)

- Switched `STANDBY` wake spotting to lightweight `VoskCommandRecognizer` (`standbyWakeMode = true`) while reserving ~650 MB `SherpaParakeetRecognizer` for `ACTIVE` command recognition, eliminating continuous idle Parakeet inference.
- Added multi-segment VAD utterance aggregation (`CONTINUATION_HOLD_MS = 700ms`), incremental `onPartial` previews, and unused `SILENCE_TIMEOUT_MS` enforcement in `SherpaParakeetRecognizer`.
- Replaced permanent `parakeetFailed` lockout in `SpeechRecognizerEngineProvider` with exponential cooldown (`30s..300s`) and automatic restoration via `reportEngineSuccess`.
- Tightened `WakeModePolicy` against standalone ordinary English false positives (`vaccine`, `oxygen`, `boxing`, `watson`, `works`, `vox`) and mid-sentence triggers while keeping greeting-framed homophone wake fallbacks.
- Scoped `SpeechNormalizer` ambiguous phonetic rules (`your job`, `wassup`, `lock up`) strictly to action/verb context so conversational prose remains intact.
- Fixed the half-sample DFT bug (`step 2` → full `FRAME_SIZE = 256` with precomputed twiddle tables) in `SpeakerVerifier` (`VOICEPRINT_VERSION = 2`) and added `legacyProfilesNeedingUpgrade` UI migration alerts in `SpeakerProfileRepository` + `VoiceProfilesDialog`.
- Unified HAL AudioEffect ownership (`VoiceInputService` via `onAudioSessionReady`), removed dead `requestAudioFocus`/`releaseAudioFocus` code, and wired real dBFS RMS + clipping telemetry in `VoiceSessionCoordinator`.
- Added screen-signature transition polling and `MAX_STUCK_STEPS` loop guard in `PilotAgentEngine`, honest intent resolution in `CameraCapability`, and extracted modular `ClockIntentParams` + `CommunicationIntentExtractor`.

### Stabilization Update — December 2026 (Batch 2: Execution Reliability & Unified Confirmations)

- Added real post-condition verification in `SystemCapability` for volume (`AudioManager` before/after levels), mute/unmute, torch (`CameraManager.TorchCallback`), brightness write-back, battery saver (`PowerManager`), location (`LocationManager`), airplane mode (`Settings.Global`), settings screen (`VoxynAccessibilityService`), and global accessibility screenshot/lock actions.
- Added accessibility foreground package verification to `AppCapability.verify()` with non-a11y fallback compatibility.
- Replaced `org.json` calls inside `MemoryRepository` with `SimpleJson` (fixing JVM unit-test persistence stubs) and added persistent spoken-name contact aliases (`saveContactAlias`/`cachedContactAliases`) wired into `ContactResolver`.
- Enabled confirmed direct SMS dispatch in `powerUser` flavor (`BuildConfig.DIRECT_SMS_ALLOWED` + `"confirmed" == "true"` + `SEND_SMS` grant) with automatic compose handoff on `playSafe`.
- Integrated `DistanceProvider` into `NavigationCapability` for road distance/travel-time estimates in multi-stop and distance routes.
- Unified Dynamic Island button confirmations (`IslandApprovalRequest`, `IslandExpandedPanel`, `OverlayService`, `VoxynEngine.resolvePendingApproval`) with 30s expiration checks, full recipient+channel+body read-back, and honest OS handoff descriptions for `Unverified` external intents.

### Stabilization Update — December 2026 (Batch 3: Intelligence, Context & Memory)

- Added atomic `SimpleJson` disk persistence (`voxyn_learned_commands.json`) to `LearnedCommandStore` and wired lookup + post-verification learning for low-risk shortcuts in `VoxynEngine`.
- Connected `ContextualMemoryExtractor` (respecting `memory.isAutoMemoryEnabled()`), `ContextEngine.getContextSummary()`, and stored personal notes/preferences into `VoxynEngine`'s AI context pipeline.
- Added `"Memory"` (`MemoryPrivacyDialog`) in `MainScreen` + `VoxynViewModel` for viewing/deleting saved personal notes, wiping memory, toggling automatic fact extraction, and resetting learned command shortcuts.
- Integrated `MorningBriefingBuilder` + `StudyScheduleHelper` + todos + reminders + weather/news signals for `"morning briefing"` / `"daily briefing"` and deadline queries.
- Upgraded `HybridGeneralResolver` with parallel DuckDuckGo + Wikipedia web synthesis and provenance updates (`lastSourceTitle`/`lastSourceUrl`/`lastRetrievedAtMs`) pushed to `IslandSurfaceStore`.

### Stabilization Update — December 2026 (Batch 4: Autonomous Pilot & Multimodal Vision)

- Added resumable `PausedPilotSession` state and `resumeAfterApproval` continuation in `PilotAgentEngine` synced with `VoxynEngine.resolvePendingApproval` and `IslandApprovalRequest` (approving via voice `"yes"` or Dynamic Island **Confirm** executes the paused step and resumes the loop).
- Added a deterministic `planOfflineStep` fallback planner inside `PilotAgentEngine` (supporting Maps multi-stop routes, direct taps, scroll/back/home, and app launches when offline or without cloud API keys) plus live `plannerStepText` telemetry to `IslandSurfaceStore`.
- Implemented free-tier BYOK `GeminiVisionProvider` (`gemini-2.0-flash:generateContent`) and `ScreenVisionAnalyzer` behind `VisionProvider`, backed by API 30+ `VoxynAccessibilityService.captureScreenJpegBytes()` (guarded by `SensitiveScreenGuard`) with redacted Accessibility text fallback when offline or unconfigured.
- Added `"ANALYZE_SCREEN"` intent routing and `ACTION_SEND` (`image/*`) share support in `MainActivity` + `VoxynViewModel.analyzeSharedImage`.

### Stabilization Update — December 2026 (Batch 5: Dynamic Island Live Controls & Pet Ecosystem)

- Upgraded `IslandExpandedPanel` with inline **Edit / Type** transcript correction (`"Run"` submits edited command), live `Pilot Execution` step indicator (`plannerStepText`), clickable **Web Source** card showing source name, relative freshness, and link launch, plus a live confirmation countdown timer.
- Wired real `ConnectivityManager.NetworkCallback` updates in `OverlayService` to keep `PetStateBridge.setNetworkAvailable` synced with live network changes.
- Added persisted companion care progression (`bondXp`, `bondLevel`, `streakDays`, `completedTasksCount`, `lastCareDayEpochDay`) in `PetPreferencesRepository` and `PetWardrobeConfig` with backward-compatible DataStore defaults, surfaced inside `PetInteractiveStage` and incremented solely on genuine pet taps and verified voice task completions (`VoxynEngine.learn`).

### Stabilization Update — December 2026 (Batch 6: Ecosystem, SDK & Release Readiness)

- Added `CapabilityValidator` and `CapabilityRegistry.validateAll()` health checks surfaced in `VoxynViewModel.exportDiagnosticReport()`.
- Implemented `HttpVoiceServerClient` backing `ExternalVoiceServerClient` (localhost Piper/Kokoro/VoiceStudio `/v1/audio/speech` + `/synthesize` WAV synthesis and `AudioTrack` playback; updated `network_security_config.xml` to permit `localhost` alongside `127.0.0.1`).
- Implemented `LanNsdMeshTransport` backing `OfflineMeshTransport` using Android `NsdManager` (`_voxyn._tcp.`) and AES-256-GCM encrypted `MeshPacket` TCP transport.
- Implemented accelerometer-based `GestureListenerService` (`AccelerometerGestureDetector`: double-peak shake-to-wake + face-down flip-to-standby with hysteresis cooldowns).
- Bumped `versionCode = 31`, `versionName = "1.0.30"`.

---

# Before Every Commit

Verify:

✓ Architecture unchanged
✓ Pipeline preserved
✓ Documentation updated
✓ No regressions
✓ Logging added
✓ Permissions verified
✓ Tests completed (100% passing)

---

End of Document
