# V2 Implementation Status — Audit

## Branch: feature/v2-always-on-screen-agent
## Latest commit: 51432cf
## Target: Nokia 3.4, Android 12, 4GB RAM

## Classification legend
- COMPLETE AND TESTED — real functionality, automated tests pass
- IMPLEMENTED BUT NOT DEVICE VERIFIED — real code, compile passes, runtime untested on device
- PARTIALLY IMPLEMENTED — real core, missing acceptance criteria pieces
- SCAFFOLD ONLY — class/interface exists but no real behavior
- NOT IMPLEMENTED — missing entirely
- BLOCKED BY EXTERNAL DEPENDENCY — needs account/model/device/backend not available

---

## Module-by-module audit

### M01 First-Run Setup & Permissions
Status: SCAFFOLD ONLY
Files: app/src/main/java/com/mobiagent/ai/ui/OnboardingScreen.kt
Details: OnboardingScreen shows static text steps (Welcome, App Allowlist, Permissions, Provider, Voice, Privacy, Summary) with Next/Finish but does not collect selections, does not persist allowlist, does not guide Accessibility activation, does not request permissions. SettingsScreen exists and handles API key, language, TTS, theme, data clearing.
Next: Build real onboarding flow that persists allowlist, permissions, provider, voice, privacy choices into DataStore/SecretStore.

### M02 Android App Control & Accessibility
Status: SCAFFOLD ONLY
Files: app/src/main/java/com/mobiagent/ai/accessibility/MobiAccessibilityService.kt, res/xml/accessibility_service_config.xml, manifest service declaration
Details: MobiAccessibilityService has empty onAccessibilityEvent/onInterrupt callbacks. No tap/type/scroll/read UI actions. No allowlist enforcement before actions. No app control actions beyond OpenAppTool (launch intent).
Next: Implement Accessibility action dispatch (tap, type, scroll, read visible text) gated by user allowlist and explicit approval.

### M03 Messaging Automation
Status: PARTIALLY IMPLEMENTED
Files: app/src/main/java/com/mobiagent/ai/messaging/MessageDraft.kt, MessagingController.kt
Details: MessageDraft and MessagingController exist; MessagingController opens an ACTION_SEND share intent but does not verify send, does not show draft for review in-app, does not enforce "approve before send" inside MobiAgent UI, no recipient disambiguation, no WhatsApp-specific handling.
Next: Build in-app draft preview + explicit approval UI + send execution + result reporting ("opened/drafted/sent/unknown").

### M04 Advanced AI Memory
Status: PARTIALLY IMPLEMENTED
Files: memory/MemoryEntity.kt, MemoryDao.kt, MemoryDatabase.kt, MemoryRepository.kt
Details: Room entity/DAO/database + repository with save, search, contextFor. ConversationSessionManager saves user text to memory on sendText. Missing: encryption at rest, retention controls, memory viewer/edit/delete/export, cloud sync disabled by design (correct), sensitivity classification, automatic extraction.
Next: Add encrypted fields, retention purge, memory UI (viewer/edit/delete/export), sensitivity labels, automatic low-risk extraction.

### M05 In-Chat Web Research
Status: NOT IMPLEMENTED
Files: app/src/main/java/com/mobiagent/ai/research/ResearchEngine.kt (status string only)
Details: ResearchEngine returns a static status string. No HTTP search, no source collection, no citations, no verification, no research history.
Next: Implement real web search HTTP client, source extraction, citation links, in-chat research results, error handling for blocked/CAPTCHA sites.

### M06 Coding & Project Builder
Status: NOT IMPLEMENTED
Files: app/src/main/java/com/mobiagent/ai/project/ProjectBuilder.kt (status string only)
Details: ProjectBuilder returns static status. No project workspace, no file management, no import/export, no GitHub integration, no build/test status, no preview, no downloadable deliverables.
Next: Implement project workspace (internal files dir), file create/edit/delete, export ZIP via SAF, import, build/test status tracking, sandboxed preview note.

### M07 Multi-Agent System
Status: SCAFFOLD ONLY
Files: app/src/main/java/com/mobiagent/ai/agents/AgentOrchestrator.kt (status string only)
Details: AgentOrchestrator returns static status. No role routing, no parallel execution, no agent status/progress, no reviewer validation, no provider availability checks.
Next: Implement orchestrator that routes to Research/Coding/Web/Testing/PM roles using available providers/tools, sequential + bounded parallel, artifact collection, reviewer validation.

### M08 Multi-Task & Autonomous Workflow
Status: PARTIALLY IMPLEMENTED
Files: tasks/TaskEntity.kt, TaskDao.kt, TaskDatabase.kt, TaskQueueManager.kt; data/AppDatabase.kt, data/TaskEntity.kt, data/TaskStepEntity.kt, data/ApprovalRecordEntity.kt
Details: TaskQueueManager has enqueue, status transitions, recoverInterrupted (marks running->queued). AppDatabase has full task/step/approval schema with cascade delete. Missing: DAG dependencies, priorities beyond int, retry/backoff, pause/resume/cancel, timeouts, notifications, duplicate-action prevention, recovery after reboot.
Next: Add retry/backoff, pause/resume/cancel, duplicate prevention, persistent recovery after process death/reboot, notifications.

### M09 Settings & AI Provider Manager
Status: PARTIALLY IMPLEMENTED
Files: SettingsScreen.kt, HomeViewModel.kt (provider section), providers/GeminiProvider.kt, providers/ProviderManager.kt, security/SecretStore.kt
Details: SettingsScreen has API key save/delete/test, model ID, language, TTS, theme, permissions link, data clear. GeminiProvider has validateKey + generateText with full error handling. ProviderManager is a status string. Missing: provider capability matrix, fallback behavior, per-provider limits, usage/cost controls, wake-word settings, screen-share settings in settings, app allowlist in settings, memory controls.
Next: Move screen-share duration, wake word, app allowlist, memory controls into SettingsScreen; add provider capability matrix and fallback; mask keys everywhere (already done).

### M10 Urdu Voice Identity & Gender Grammar
Status: SCAFFOLD ONLY
Files: app/src/main/java/com/mobiagent/ai/voice/UrduVoiceIdentity.kt
Details: UrduVoiceIdentity has a naive suffix replacement (رہا/رہی) — not real grammatical agreement across past/present/future/compound verbs/mixed Urdu-English. No TTS voice selection by gender. Not connected to AI response generation.
Next: Implement proper Urdu gender agreement templates, connect to response generation, voice selection in Settings, test both voices.

### M11 External AI Platform Integrations
Status: NOT IMPLEMENTED
Files: None specific (scaffolds in agents/research/project)
Details: No Freebuff AI, Google AI Studio, Antigravity integration. No capability registry for external tools. No browser/Accessibility automation for external platforms.
Next: Implement provider-neutral ExternalToolAdapter interface; register Freebuff/Google AI Studio/Antigravity as future-approved; official API first, then authorized UI automation; no credential storage.

### M12 Performance, Storage, RAM & Battery
Status: NOT IMPLEMENTED
Files: None
Details: No APK size measurement, no RAM/PSS tracking, no battery measurement, no cache cleanup, no battery saver mode, no resource cleanup verification.
Next: Add resource cleanup verification (already in stop() paths), cache cleanup, diagnostics screen additions, measurement hooks (no invented numbers).

---

## Cross-cutting V2 features audit

### Always-On Voice
Status: IMPLEMENTED BUT NOT DEVICE VERIFIED
Files: service/AssistantForegroundService.kt, session/ConversationSessionManager.kt, audio/AudioCapturePipeline.kt, audio/AudioPlayback.kt, voice/VoiceController.kt, wake/VoskWakeWordEngine.kt, ui/HomeViewModel.kt
Details: Foreground service with notification + Stop, hands-free session manager with turn-based VAD, audio capture/playback, wake-word engine scaffold (model NOT bundled), SpeechRecognizer STT + TTS. Missing: Vosk model provisioning/download, wake-word runtime verification, E2E hands-free verification.

### Live Screen Sharing
Status: IMPLEMENTED BUT NOT DEVICE VERIFIED
Files: screen/ScreenCaptureController.kt, screen/ScreenShareManager.kt, service/ScreenCaptureForegroundService.kt, ui/ScreenTab.kt, ui/HomeViewModel.kt
Details: MediaProjection capture controller (PixelFormat.RGBA_8888), screen share manager with 2/5/10 min durations, timer tick, 15s warning, auto-stop, separate foreground service, voice independence. Missing: on-device frame JPEG validation, E2E screen-aware Q&A.

### Screen Sharing Durations
Status: COMPLETE — exactly 120/300/600 seconds, default 120 (2 min), selector chips in ScreenTab, enforced in HomeViewModel.setScreenDuration.

### App Launch
Status: PARTIALLY IMPLEMENTED
Files: apps/AppCatalog.kt, tools/OpenUrlTool.kt
Details: AppCatalog lists launchable apps; OpenUrlTool validates package launchable. Missing: real tap/type/scroll Accessibility actions.

---

## Blockers (external dependencies)
1. No Nokia 3.4 / Android 12 device — all runtime tests NOT DEVICE VERIFIED
2. No Vosk model asset bundled — wake-word runtime unverified; download-on-demand not implemented
3. No cloud backend selected by owner — cloud sync disabled by design (correct per PRD)
4. No Gemini API key / provider accounts — provider connection testing cannot run
5. GitHub Actions CI not triggered from this environment — no APK artifact produced here

---

## Next implementation step
Resume from Module 01 — replace OnboardingScreen scaffold with a real guided flow that persists allowlist/permissions/provider/voice/privacy choices.