# V2 Device Test Guide — Urdu

## Pehle install karein
- APK file `MobiAgent_AI_V2_FINAL.apk` install karein (Android 12+).
- App open karein, onboarding wizard complete karein.

## Permissions
- Microphone permission grant karein (voice input ke liye).
- Notifications permission grant karein (task results ke liye).
- Accessibility service: Android Settings → Accessibility → MobiAgent enable karein (app-local allowlist bhi set karein).

## Always-on voice
1. Assistant toggle ON karein.
2. Foreground service notification "Listening for Hey Mobi" dikhna chahiye.
3. "Hey Mobi" bolo → "Listening to you" state.
4. Panch (5) consecutive turns bolo bina manual Send ke.
5. Stop button (notification) dabao → mic release, state OFF.

## Wake word
- Vosk model: Settings → "Download & install model" (network + storage required). Checksum verify hoga.
- Bina model ke SpeechRecognizer fallback use hota hai (network dependency).

## Screen sharing
1. Screen tab → duration select (2/5/10 min).
2. "Start Screen Share" → Android consent dialog.
3. Timer + notification visible; 15s warning.
4. Auto-stop at duration end; frames stop.
5. Extension test: active session → select longer duration → remaining time update.

## Messaging
- WhatsApp send draft opens WhatsApp; delivery NOT claimed by MobiAgent.
- Approval dialog shows exact payload + hash; edit recipient/message possible.

## Memory
- Add/edit/pin/delete/search/export memory.
- Sensitive text (password/OTP/card) rejected.

## Known unverified (device pe test karna baqi)
- Wake word actual trigger
- MediaProjection frame capture
- TTS Urdu pronunciation
- Accessibility tap/type on real apps
- Battery measurements
- Hands-free E2E turns
