# V2 Release Notes — MobiAgent AI

Version: 2.0.0 (versionCode 2)
Package: `com.mobiagent.ai`
minSdk: 31, targetSdk: 34

## Highlights
- Always-on voice assistant with wake word "Hey Mobi", foreground service + persistent notification + Stop.
- Vosk offline wake-word model (openly licensed, Apache 2.0) with explicit provisioning and integrity verification; SpeechRecognizer fallback.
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
- APK: `MobiAgent_AI_V2_FINAL.apk` (110,749,172 bytes; includes bundled 41,205,931-byte Vosk wake-word model zip)
- SHA-256: `445e80a24d6d38e6732d3cd1c6fd99e45b9160b341b4843899941b5f53789fa2`
- Unit tests: 125 passing, 0 failures
- Lint: clean
- CI artifact `MobiAgent_AI_V2_COMPLETE_FINAL_APK`: run 52547414892 success

## Known limitations
- All runtime/device behavior NOT DEVICE VERIFIED (no Nokia 3.4 / Android 12 device available).
- Live Gemini API behavior not exercised (no API key).
- Cloud sync disabled (no approved backend).
- Wake-word runtime unverified on device.
- Project preview sandbox (C-02) not implemented.
- Memory cloud tombstones (MEM-05) not implemented because cloud is disabled.
- Heavy project build/test runs on CI only.
