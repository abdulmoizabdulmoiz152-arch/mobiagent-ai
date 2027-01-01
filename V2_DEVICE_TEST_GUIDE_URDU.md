# V2 Device Test Guide — Urdu

## Pehle install karein
- GitHub Actions artifact `MobiAgent_AI_V2_COMPLETE_FINAL_APK` download karein; `MobiAgent_AI_V2_FINAL.apk` extract karein aur `.sha256` se verify karein.
- APK install karein (Android 12+), app open karein, onboarding complete karein.

## Permissions
- Microphone permission grant karein (voice input / wake word / STT ke liye).
- Notifications permission grant karein (foreground service + task results).
- Contacts permission **optional** hai: agar grant karein to WhatsApp contact saved name se resolve hoga; warna WhatsApp UI search (Accessibility connected ho to) use hogi.
- Accessibility service: Android Settings → Accessibility → MobiAgent enable karein; Apps tab mein target app (WhatsApp / WhatsApp Business) allowlist karein.

## Always-on voice
1. Assistant ON karein (200dp circular button).
2. Foreground service notification dikhna chahiye; state pehle STARTING/INITIALIZING phir LISTENING FOR "HEY MOBI" ho.
3. "Hey Mobi" bolo → CAPTURING YOUR SPEECH state; phir apna sawal/command bolo.
4. Expect: transcript chat mein dikhe, jawab aaye, TTS bole, aur assistant wapas LISTENING FOR "HEY MOBI" par aa jaye.
5. Panch (5) consecutive turns bolo bina manual Send ke; agar mic permission ya speech service issue ho to honest error/notice dikhna chahiye, fake LISTENING nahi.
6. Stop button (notification) ya circular OFF dabao → mic release, state OFF.

## Wake word
- Offline Vosk model APK ke andar bundled hai aur pehli baar verified extract hota hai (size 41,205,931 bytes, SHA-256 `30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498`).
- Agar Vosk load/start fail ho to Auto mode mein platform SpeechRecognizer fallback use hota hai; Settings mein wake engine mode (auto/vosk/platform) select kar sakte hain.
- Voice diagnostics (Home/Settings) mein engine, audio source, frame count, RMS aur fixed wake event label dikhta hai; ambient transcript diagnose log mein store nahi hota.
- Vosk model English-only hai; Urdu/English spoken commands Android SpeechRecognizer/TTS se hote hain (agar device locale support kare).

## WhatsApp contact workflow
1. Pehle ek normal test contact se WhatsApp chat approve karein; approval dialog mein recipient aur exact message dikhna chahiye aur edit ho sakta hai.
2. Bolo: "Hey Mobi, WhatsApp par Mukarram ko Salam bhejo" (ya typed command).
3. Approval dialog mein recipient name aur message review karke Approve karein.
4. Expected: WhatsApp/WhatsApp Business khule, contact resolve ho (saved name via Contacts ya WhatsApp search), message field mein exact approved text enter ho, Send tap ho, aur success sirf tab report ho jab composer clear ho aur nayi matching message chat mein dikhe.
5. Agar do contacts match karein ya Accessibility connected na ho: koi guess/send nahi hoga; honest message/options dikhenge (manual draft NOT sent / delivery NOT confirmed).
6. Duplicate protection: wahi message usi recipient ko 10 minute ke andar dobara approve karne par duplicate guard rok dega.
7. Bina approval ke koi message send nahi hona chahiye.

## Screen sharing
1. Screen tab → duration select (2/5/10 min, default 2).
2. "Start Screen Share" → Android MediaProjection consent dialog.
3. Timer + notification visible; 15s warning; duration end par auto-stop.
4. Independent of voice: screen share band/on karne se assistant voice service band nahi honi chahiye.

## Messaging (direct phone / share handoff)
- `whatsapp_send` phone number ke saath WhatsApp draft kholta hai; delivery NOT claimed.
- `share_text_to_app` Android share sheet kholta hai; delivery NOT claimed.
- Approval dialog exact payload + hash dikhata hai.

## Memory
- Add/edit/pin/delete/search/export memory.
- Sensitive text (password/OTP/card) rejected.

## Known unverified (device pe test karna baqi)
- Wake word actual trigger + false-positive rate
- Real PCM/RMS aur VOICE_RECOGNITION → MIC fallback on Nokia 3.4
- Urdu/English STT/TTS pronunciation
- Accessibility tap/type/search/WhatsApp send verification on real WhatsApp UI
- MediaProjection frame capture + screen-share timer
- Battery measurements
- Hands-free E2E turns and auto-return after TTS
