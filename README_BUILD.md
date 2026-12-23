# MobiAgent AI — Build Instructions

This is a ready-to-build Android project scaffold (single-module MVP) following the MobiAgent AI specification package.

## Requirements
- JDK 17
- Android Studio (or command-line Android SDK) with:
  - Android SDK Platform 35 (minSdk 31, targetSdk 35)
  - Android build-tools + platform-tools (adb)
- Gradle 8.7+ (wrapper included via settings)

## Build
1. Open `mobiagent-app/` in Android Studio.
2. Sync Gradle.
3. Run `./gradlew assembleDebug`.
4. APK output: `app/build/outputs/apk/debug/app-debug.apk`

## Honest status
- Scaffold only: MainActivity, MobiAgentApplication, HomeScreen (ON/OFF + text input + send), Material 3 theme.
- P0 vertical slice (Gemini key setup, STT/TTS, tool registry, approval gate, Room/DB, task progress, verification) is specified in `docs/` of the package and is NOT yet implemented here. This environment had no Android SDK, so no compilation or APK verification was possible. See `../RESEARCH_AND_ENVIRONMENT_REPORT.md`.
- Do not claim this build is complete; implement the remaining P0 modules per `prompts/EXECUTION_CHECKLIST.md` and `docs/10_TEST_PLAN_AND_ACCEPTANCE.md`.