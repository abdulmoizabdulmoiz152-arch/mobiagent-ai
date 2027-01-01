# V2 Release Notes — MobiAgent AI

Version: 2.0.0 (versionCode 2)
Package: `com.mobiagent.ai`
minSdk: 31, targetSdk/compileSdk: 34
Branch: `fix/v2-voice-whatsapp-intelligence`
Code repair commit: `780c6898dd9ce4a171913cca2307284553ec600b`

## Highlights
- Always-on voice assistant with wake word "Hey Mobi", foreground service + persistent notification + Stop.
- Vosk offline wake word with verified bundled model, real PCM-16/RMS diagnostics, silent-mic detection, `VOICE_RECOGNITION → MIC` fallback, deferred wake confirmation, and platform SpeechRecognizer fallback.
- Safe single-microphone ownership across wake engine, SpeechRecognizer capture, and TTS return; fatal VM errors are never swallowed by recovery helpers.
- WhatsApp contact-resolution workflow: optional Contacts lookup, English/Roman Urdu/Urdu matching with honorific removal and fuzzy matching, duplicate-contact disambiguation, WhatsApp + WhatsApp Business, semantic Accessibility UI search, explicit recipient/message approval, and post-send outgoing verification. Never sends without approval or guesses among multiple matches.
- Live screen sharing with exact 120/300/600 second durations, visible timer, 15s warning, auto-stop, extension.
- Real screen-understanding pipeline sending captured frames to a vision-capable Gemini provider.
- Encrypted local memory (Android Keystore AES/GCM) with CRUD, search, pin, export, context injection.
- Multi-agent orchestration with dependencies, retries, fallback, reviewer, conflict reporting.
- Persistent task queue with retry/backoff/recovery/cancellation/dedupe.
- Provider manager with capability matrix, vision detection, fallback, status reporting.
- Urdu grammatical gender transform connected to chat reply and TTS.
- Honest external integration status (Freebuff / Google AI Studio / Antigravity: NOT_CONFIGURED).
- Performance/storage/battery monitoring with honest unavailable values.

## Build
- Local APK: `app/build/outputs/apk/debug/app-debug.apk`
- Size: 111,750,286 bytes (includes bundled 41,205,931-byte Vosk wake-word model zip)
- Local SHA-256: `2156532caf38cad4d1f0928745500d426dc18283bde7c4052c535736c6a9a82e`
- Unit tests: 149 passing, 0 failures, 0 errors, 0 skipped
- Lint: BUILD SUCCESSFUL, 0 errors, 44 warnings
- CI: artifact `MobiAgent_AI_V2_COMPLETE_FINAL_APK` → `MobiAgent_AI_V2_FINAL.apk` + `.sha256`; run URL for final HEAD recorded in final handoff report.

## Known limitations
- All runtime/device behavior **NOT DEVICE VERIFIED** (no Nokia 3.4 / Android 12 device or adb available).
- Live Gemini API behavior not exercised (no API key).
- Cloud sync disabled (no approved backend).
- Vosk bundled wake model is English-only; spoken Urdu/English commands use Android SpeechRecognizer/TTS where the device provides those locales.
- Project preview sandbox (C-02) not implemented.
- Memory cloud tombstones (MEM-05) not implemented because cloud is disabled.
- Heavy project build/test runs on CI only.
