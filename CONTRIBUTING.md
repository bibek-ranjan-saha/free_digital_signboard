# Contributing to Free Digital Signboard

Read the build instructions in the [README](README.md). The app is a small Java Android TV project with a plain HTML, CSS, and JavaScript dashboard served from APK assets. The player and the HTTPS server share a playlist store. Publishing uses a revision check and an atomic file replacement so the TV reads a complete playlist.

## Before opening a pull request

- Run `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`.
- For a screen or remote interaction change, include the TV model or emulator image and Android version you tested.
- For browser changes, check a desktop window and a narrow mobile viewport.
- Include photos you own or use small synthetic media when reporting playback issues. Leave pairing codes, bearer tokens, and private-network details out of screenshots and logs.

## Android TV smoke test

1. Install the debug APK. Open it from the TV launcher and use the D-pad to open and exit settings.
2. From a device on the same private Wi-Fi subnet, verify the certificate fingerprint, pair, and make two slides with different durations. Before publishing, the TV should show its previous playlist. Publish and confirm both slides loop on screen.
3. Upload and publish a valid photo and a muted MP4. Check that the video advances at completion or at the configured maximum duration. Put one slide outside its schedule and check that it is skipped.
4. Stop editing on the TV. The browser should lose access. Restart the app with Wi-Fi unavailable and confirm the last published playlist still plays.

Start with a small change and describe what viewers or operators gain. Keep playback readable from across the room, and update docs for changes to setup or security.
