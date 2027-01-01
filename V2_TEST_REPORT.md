# V2 Test Report — MobiAgent AI

Branch: `fix/v2-voice-whatsapp-intelligence`
Code repair commit: `780c6898dd9ce4a171913cca2307284553ec600b`
Date: 2027-01-01
Device target: Nokia 3.4 / Android 12 (**NOT DEVICE VERIFIED in this environment**)

## 1. Automated results (local ARM64 host)
Command:
`./gradlew -Pandroid.aapt2FromMavenOverride=/data/user/0/ai.antigem/files/usr/bin/aapt2 :app:kspDebugKotlin :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain`

- `:app:kspDebugKotlin` → BUILD SUCCESSFUL
- `:app:compileDebugKotlin` → BUILD SUCCESSFUL
- `:app:testDebugUnitTest` → BUILD SUCCESSFUL
- `:app:lintDebug` → BUILD SUCCESSFUL (0 errors, 44 warnings)
- `:app:assembleDebug` → BUILD SUCCESSFUL

Test count: **149 tests, 0 failures, 0 errors, 0 skipped** across 14 suites.

| Test suite | Tests |
|---|---:|
| AuditRegressionTest | 13 |
| GeminiProviderMockedResponseTest | 24 |
| PolicyEngineTest | 10 |
| SecurityAndProviderTest | 6 |
| TaskPlanValidatorTest | 10 |
| V2AppControlVoiceFixTest | 5 |
| V2CoreUnitTest | 19 |
| V2FullAuditRepairTest | 9 |
| V2OrchestrationQueueTest | 16 |
| V2ResearchProviderTest | 14 |
| V2VoicePipelineTest | 6 |
| V2VoiceWhatsAppIntelligenceTest | 5 |
| V2VoiceWhatsAppReliabilityTest | 10 |
| VoiceControllerHelpersTest | 2 |

## 2. New reliability coverage (`V2VoiceWhatsAppReliabilityTest`)
- Fatal `VirtualMachineError`/`ThreadDeath` rethrow via `FatalErrors`; ordinary failures still captured.
- Wake confirmation gate: partial wait, finalized inline command preservation, rejection of non-matching final, bounded timeout once per pending candidate, blank-final fallback.
- Privacy-safe wake diagnostics: fixed labels only, no transcript.
- Short synchronous mic-release handoff delay.
- Contact matching: honorific-only rejection, multiple strong matches never guessed, duplicate exact names ambiguous, single fuzzy match safe, dedupe across `+92`/`0` phone formats.
- Duplicate-send guard: checking does not record; recording only after action; separate named recipients; time window expiry.
- Outgoing message verification: cleared composer required, new matching message required vs baseline, suffix tolerance, long preview rejection.
- Chat-title matching: chrome/timestamps/previews rejected, prefix lookalikes rejected, row-hinted exact contact title accepted.

## 3. What is NOT tested / NOT verified
- No instrumentation/Room DB runtime tests on device.
- No physical device/emulator/adb → runtime microphone, wake word, STT, TTS, Accessibility automation, WhatsApp delivery, MediaProjection/screen-share timer, reconnect, battery behavior are **NOT DEVICE VERIFIED**.
- No live Gemini API key → live provider/Live/vision/research network behavior not exercised live.
- No cloud backend → cloud sync remains disabled by design.
- Local `aapt` binary is x86_64 and cannot execute on this ARM64 host; local manifest verification used `aapt2 dump badging`, and CI workflow runs Android build-tools `aapt dump badging` on Ubuntu.

## 4. Lint
- `:app:lintDebug` completed with **0 errors** and 44 warnings (dependency/plugin version update notices).

## 5. APK
- Package: `com.mobiagent.ai`
- Version name: `2.0.0`, version code `2`
- minSdk 31, targetSdk/compileSdk 34
- Local path: `app/build/outputs/apk/debug/app-debug.apk`
- Size: **111,750,286 bytes**
- Local SHA-256: **`2156532caf38cad4d1f0928745500d426dc18283bde7c4052c535736c6a9a82e`**
- ZIP integrity: `unzip -t` → No errors detected
- Bundled Vosk asset: `assets/vosk-model-small-en-us-0.15.zip`, 41,205,931 bytes, stored uncompressed, SHA-256 `30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498` (matches expected model spec).
- CI artifact `MobiAgent_AI_V2_COMPLETE_FINAL_APK` is rebuilt by GitHub Actions for final HEAD; its own `.sha256` is generated in CI and may differ from the local debug-signed APK hash. Exact final run URL/artifact download URL/checksum are recorded in the final handoff report.
