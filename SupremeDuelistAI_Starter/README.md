# Supreme Duelist AI — Motion Lab (V0.1)

Android app starter for reviewing user-selected Supreme Duelist Stickman gameplay recordings after a match.

## Current V0.1
- Select a recorded video through Android's document picker.
- Read its filename, duration, resolution, and first frame.
- Keep analysis local to the device.

## Build
The GitHub Actions workflow in `.github/workflows/build-apk.yml` builds a debug APK and uploads it as an artifact.

1. Open the repository's Actions tab.
2. Select **Build Android APK**.
3. Run the workflow on the `main` branch.
4. Download `supreme-duelist-ai-debug-apk` from the completed run's Artifacts section.

## Safety and scope
This app is for offline, post-match video review and practice feedback. It does not automate gameplay, inject inputs, modify game memory, bypass anti-cheat, or interfere with live matches.
