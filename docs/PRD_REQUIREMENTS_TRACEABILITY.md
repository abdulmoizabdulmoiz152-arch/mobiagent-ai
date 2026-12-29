# MobiAgent AI V2 — PRD Requirements Traceability

Date: 2026-12-30 (voice repair phase)
Branch: `feature/v2-always-on-screen-agent`
Device target: Nokia 3.4, Android 12, 4GB RAM (physical verification pending)

Status legend: COMPLETE (implemented + automated verified), PARTIALLY COMPLETE, NOT IMPLEMENTED, BROKEN, NOT VERIFIED, BLOCKED.

| Req ID | Original PRD Ref | Expanded PRD Ref | Current Status | Evidence | Required Action | Final Test |
|---|---|---|---|---|---|---|
| R01 | §4.2 ON/OFF control | Directive §9 | COMPLETE (code) | `HomeScreen.kt` large 200dp circular central ON/OFF control, `HomeViewModel.toggleAssistant`, state mapping fixed | Device confirm | Device tap pending |
| R02 | §4.1 lifecycle states | Directive §4 | COMPLETE | `AssistantState`, `AssistantStateStore`, service state collection | None | State mapping unit test |
| R03 | §4.2 FGS notification | Directive §3 | COMPLETE | `AssistantForegroundService` startForeground with type, Stop action | None | Service lifecycle device test pending |
| R04 | §4.2 crash-free startup | Directive §3 | COMPLETE (code + tests) | Root cause: early return before startForeground on missing permission → Android 12 FGS timeout crash. Fixed via permission gating + ServiceCompat.startForeground + explicit type | Device confirm | Crash regression tests |
| R05 | §4.3 hands-free voice | Directive §5/§6 | PARTIALLY COMPLETE (code) | Voice pipeline rewritten: wake -> Android STT capture -> existing working Gemini generateContent AI path -> TTS -> return to wake. Visible transcript via VoiceUiEvent. Replaces broken Gemini Live dependency. Device audio NOT VERIFIED | Device confirm | Device wake-word + voice test |
| R06 | §4.3 push-to-talk removed | Directive §5/§9 | COMPLETE | Push-to-talk button removed from HomeScreen; text Send always available; approved owner decision supersedes original PRD PTT/invisible-wake restrictions (user-activated visible foreground wake-word assistant documented) | None | UI inspection |
| R07 | §4.4 text input | Directive §4 | COMPLETE | HomeScreen composer + HomeViewModel.submitCommand | None | Unit tests |
| R08 | §4.5 TTS responses | Directive §5 | PARTIALLY COMPLETE | VoiceController TTS + Urdu wiring; actual audio NOT DEVICE VERIFIED | Device test | Audible response test |
| R09 | §5 Voice Studio | Directive §6 | PARTIALLY COMPLETE | Voice settings UI + voices | Device verification | UI walkthrough |
| R10 | §6 Language system | Directive §6 M10 | PARTIALLY COMPLETE | Urdu grammar transform unit tested; spoken STT/TTS not device verified | Device test | Urdu speech test |
| R11 | §7 AI providers | Directive §6 M09 | PARTIALLY COMPLETE | GeminiProvider + ProviderManager + capability matrix tested; live API not verified | User API key + device | Live connection test |
| R12 | §7.2 BYOK secure storage | Directive §6 M09 | COMPLETE | `SecretStore` Keystore AES/GCM; keys not logged | None | Security unit test |
| R13 | §8 Web research | Directive §6 M05 | COMPLETE (automated) | `ResearchEngine` real HTTP search + citations + error paths; live network not device verified | Device/network test | Research tests |
| R14 | §9.2 App control | Directive §6 M02 | COMPLETE (automated) | Intents + AccessibilityController allowlist gated | Device Accessibility test | Tap/type device test |
| R15 | §9.3 capability registry | Directive §6 M02 | COMPLETE | ToolRegistry descriptors | None | Unit tests |
| R16 | §10 task planning | Directive §6 M07/M08 | COMPLETE (automated) | AgentOrchestrator + TaskQueueManager + policy/approval | None | Orchestration tests |
| R17 | §11 approval/risk | Directive §6 M03 | COMPLETE (automated) | PolicyEngine + ApprovalCoordinator + ApprovalDialog | None | Approval tests |
| R18 | §12 task history | Directive §6 M08 | COMPLETE | Room AppDatabase + task/steps screen | None | Unit tests |
| R19 | §13 privacy | Directive §6 M04/M12 | COMPLETE (code) | Local-first encrypted memory, cloud disabled, no raw audio/screenshot persistence | None | Unit tests |
| R20 | §14 onboarding | Directive §6 M01 | COMPLETE | OnboardingScreen guided permissions + allowlist + provider + model | Device walkthrough | Device onboarding test |
| R21 | §6.3 localization/RTL | Directive §6 M10 | PARTIALLY COMPLETE | Urdu strings/grammar; full resource externalization partial | Optional polish | Lint/manual |
| R22 | §15 stability | Directive §3 | COMPLETE (code) | Exception guards in service, audio capture, wake engines | Device stress test | Regression tests |
| R23 | Expanded M01 | Directive §6 M01 | COMPLETE | OnboardingScreen + permission status refresh | None | Device walkthrough |
| R24 | Expanded M02 | Directive §6 M02 | COMPLETE (automated) | Accessibility tools + allowlist policy | Device test | Accessibility device test |
| R25 | Expanded M03 | Directive §6 M03 | COMPLETE (automated) | WhatsAppSendTool draft/preview/approval, no silent send | Device test | Messaging approval test |
| R26 | Expanded M04 | Directive §6 M04 | COMPLETE (automated) | MemoryRepository encrypted CRUD/search/injection | None | Memory tests |
| R27 | Expanded M05 | Directive §6 M05 | COMPLETE (automated) | ResearchEngine + ResearchRepository + history | Live network test | Research tests |
| R28 | Expanded M06 | Directive §6 M06 | COMPLETE (automated) | ProjectBuilder + ProjectRepository SAF import/export | Device SAF test | Project tests |
| R29 | Expanded M07 | Directive §6 M07 | COMPLETE (automated) | AgentOrchestrator decomposition/retry/fallback | None | Multi-agent tests |
| R30 | Expanded M08 | Directive §6 M08 | COMPLETE (automated) | TaskQueueManager Room DB recovery/retry/cancel | None | Queue tests |
| R31 | Expanded M09 | Directive §6 M09 | PARTIALLY COMPLETE | ProviderManager + Gemini; live API unverified | User key + device | Provider live test |
| R32 | Expanded M10 | Directive §6 M10 | PARTIALLY COMPLETE | UrduVoiceIdentity grammar + TTS; spoken device test pending | Device test | Urdu voice test |
| R33 | Expanded M11 | Directive §6 M11 | COMPLETE (honest limited) | ExternalToolRegistry adapters report NOT_CONFIGURED honestly; no fake integration | User setup if needed | Unit tests |
| R34 | Expanded M12 | Directive §6 M12 | COMPLETE (code) | PerformanceMonitor PSS/RSS/storage/battery/cache cleanup | Device profiling | Performance tests |
| R35 | Expanded screen awareness | Directive §7 | COMPLETE (automated) | ScreenShareManager 2/5/10 min, 15s warning, auto/manual stop, MediaProjection consent, vision pipeline | Device test | Screen session tests |
| R36 | Screen understanding | Directive §7 | PARTIALLY COMPLETE | Frame → vision provider → AI pipeline implemented; live API/device NOT VERIFIED | Device + API key | Screen Q&A test |
| R37 | Wake-word model | Directive §5 | COMPLETE (provisioning) | Vosk small en-us 0.15 Apache 2.0; full SHA-256 `30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498`, MD5, size 41,205,931; safe extraction | User download/device | Provisioning tests |
| R38 | Settings truthful status | Directive §6 M09 | COMPLETE | Status reflects persisted/verified state; full SHA-256 displayed | None | Settings tests |
| R39 | Automated tests | Directive §9 | COMPLETE | 114 unit tests pass (`testDebugUnitTest`) | Add device tests if emulator available | CI test log |
| R40 | APK build + artifact | Directive §11 | COMPLETE (CI) | `MobiAgent_AI_V2_COMPLETE_FINAL_APK` artifact green on run 52547414892; `MobiAgent_AI_V2_FINAL.apk`, 110,749,172 bytes, SHA-256 `445e80a24d6d38e6732d3cd1c6fd99e45b9160b341b4843899941b5f53789fa2`, ZIP integrity OK, bundled Vosk zip stored uncompressed | https://github.com/abdulmoizabdulmoiz152-arch/mobiagent-ai/actions/runs/52547414892 | CI artifact download + checksum verify |
| R41 | Physical device verification | Directive §9 | BLOCKED | No Nokia 3.4 / Android 12 device or emulator in agent environment; voice/wake/STT/TTS/Accessibility/screen-capture NOT device verified | Owner runs `V2_DEVICE_TEST_GUIDE_URDU.md` against the CI APK (SHA-256 `445e80a24d6d...`) | Device report |
| R42 | Live provider verification | Directive §6 M09 | BLOCKED | No Gemini API key available to agent (owner reports typed Gemini test works on device) | Owner supplies key in Settings | Live test |
| R43 | Voice state machine | Directive §4 | COMPLETE (code + unit tests) | `AssistantState` expanded to required states; `AssistantStateMachine` transition table; `ConversationSessionManager` rewritten with guarded transitions, single recognizer, timeout, error messages | Device confirm | `V2VoicePipelineTest` |
| R44 | Voice failure diagnosis | Directive §3 | COMPLETE (code) | Root cause: voice path used separate Gemini Live WebSocket with hardcoded `gemini-2.0-flash-live-001` (not user's working generateContent model), no UI transcript wiring, and wake fallback hot-restarted; fixed by unified STT->generateContent->TTS pipeline and stable wake engine | Device confirm | Owner spoken test |
| R45 | Wake-word aliases | Directive §5 | COMPLETE (unit tested) | `WakeWordMatcher` accepts Hey/Hi Mobi and recognizer spellings (mobi/moby/mobile/mobbi/mabi); Vosk model unchanged (Apache 2.0, full SHA-256) | Device confirm | Device spoken "Hey Mobi"/"Hi Mobi" |
