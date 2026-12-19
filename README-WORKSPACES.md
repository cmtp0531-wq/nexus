# NEXUS Workspace Redesign

## Added workspaces
- General chat and AI assistant: separate navigation destinations with the current NEXUS conversation engine.
- Coding workspace: edit HTML/JS, save locally, and run in an embedded WebView with JavaScript enabled.
- Image workspace: prompt and reference-file staging UI. A real image-generation provider is not wired into this build yet.
- Artifact library: locally saved HTML/JS artifacts can be reopened and executed in-app.
- Live camera: rear-camera preview, on-device ML Kit image labels, and still-photo capture to the app's private artifact directory.
- Remote workspace: opens the existing Firebase-authenticated multi-device remote-control workflow in `CloudScreen`.
- Face gaze: front-camera face tracking remains on the home character; frames are processed on-device and are not uploaded.

## Important implementation boundaries
- The camera's continuous recognition is on-device ML Kit image labeling, not a Gemini Live streaming session. The "recognition result question" action sends recognized label text to the NEXUS agent; it does not stream camera frames to the LLM.
- Text/code attachments are read into the chat prompt. Image attachments are listed in the UI but are not yet passed as image payloads to the chat model.
- Remote control uses the existing account pairing, verification, and device authorization flow. It is not an unrestricted remote desktop.
- WebView execution is intended for user-authored local HTML/JS artifacts. Do not load untrusted remote pages as if they were local artifacts.

## Build
Open the project in Android Studio and run the `app` configuration, or push to `main` and let the `NEXUS APK 빌드` GitHub Actions workflow build the signed release APK.

- Verified locally (1.0.20, JDK 17 + Android SDK 36): `./gradlew --no-daemon --max-workers=1 testDebugUnitTest assembleRelease` → BUILD SUCCESSFUL, unit tests 72/72 passed.
- Fixes applied to the original drop: added `com.google.guava:guava:32.1.3-android` (CameraX `ListenableFuture` was missing from the compile classpath — same version already came in at runtime through grpc-android) and added the missing `rememberScrollState` / `TextButton` imports in `HomeScreen.kt`.
- `version.properties` bumped to `versionCode=20` (`versionName 1.0.20`). `app/google-services.json` is the same Firebase `remix-nexus-personal` file as before (package `com.nexus.agent`), so Google sign-in and settings/remote sync keep working.
