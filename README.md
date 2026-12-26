# Free Digital Signboard for Android TV

Free Digital Signboard is an **open-source digital signage player for Android TV and Google TV**. Turn a TV into a menu board, lobby display, event screen, or digital billboard. The TV runs the player and its own browser dashboard. Edit from a device on the same Wi-Fi, then publish a playlist that keeps playing offline.

[![Free Digital Signboard with a sample café menu](docs/social.png)](docs/index.html)

## What you can display

| Where | Use it for | Start with |
| --- | --- | --- |
| Cafés and restaurants | Menus, prices, daily specials | Menu slides with two columns and breakfast or lunch hours |
| Shops and showrooms | Promotions, product photos, looping ads | Announcement, image, and muted MP4 slides |
| Schools and offices | Notices, reminders, welcome boards | Announcements with optional daily hours |
| Events and community spaces | Session times, announcements, directions | Centered event slides and two-column directions |
| Clinics and reception areas | Check-in instructions and general notices | Text and wayfinding slides with large type |

Slides play in order and loop. Daily schedules use the TV’s local time, including ranges that cross midnight. Identical start and end times mean all day. Publish up to 50 slides. Use JPEG, PNG, WebP, and MP4 files up to 100 MiB each, with a library limit of 250 files or 512 MiB on the TV. For video, H.264 in MP4 at 1080p or below is a useful starting point. Codec support depends on the device. Videos play muted.

## Install and use

1. Build the debug APK below and sideload it on an Android TV or Google TV device running Android 8.0 or later. Open **Free Digital Signboard** from the TV app launcher.
2. Press **OK** on the remote and select **Open editing**. Open the HTTPS address on a phone or computer on the same private IPv4 Wi-Fi subnet. The QR code contains the address only.
3. Inspect the TV’s self-signed certificate and compare its **entire SHA-256 fingerprint** with the one on the TV before entering the pairing code. Desktop Firefox exposes **View Certificate** under **Advanced** on the warning page. Use a browser that can show the fingerprint, and stop if it differs.
4. Pair, add or edit slides, then select **Publish to TV**. Select **Return to display** with the TV remote to hide the edit screen while keeping the editing window open.
5. Close editing from the TV or dashboard. The window also closes after 20 minutes, when the app leaves the foreground, or if the TV's Wi-Fi address changes. Previously published content stays on the TV.

Guest networks often block devices from talking to each other. Use the same regular Wi-Fi network and keep the TV app open during editing. If you restart the TV, launch Signboard again to resume playback.

## Build from source

Use JDK 17 or 21 and the Android SDK with Android 35 and Build Tools 35.0.0. Set `ANDROID_HOME` or point Android Studio at your installed SDK. The Gradle wrapper pins the Gradle version and verifies its download.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The APK is signed with a development key for testing. Use a stable release signing key for distributing upgrades. See [contributing](CONTRIBUTING.md) for the device checklist.

## Privacy and security

The TV has no editing listener until a person opens editing with the remote. The server binds to the TV's Wi-Fi address, limits clients to that subnet, and uses HTTPS with a temporary TV certificate. Pairing is one-time and attempt-limited, with one controller per editing window. The dashboard loads no remote scripts or fonts. The app keeps the playlist and media in private TV storage.

Read the [security model and reporting instructions](SECURITY.md) before using Signboard on a shared network.

## Community

Found a TV that works well? Share the model, Android version, and media settings in a GitHub issue. Bug reports, translations, accessible layouts, and device testing are welcome. If this project helps, share it with a school, shop, or community venue that already has a screen.

- [Contributing](CONTRIBUTING.md)
- [Product research](docs/research.md)
- [MIT License](LICENSE)

The static project site lives in `docs/`. To publish it at the default project URL, set GitHub Pages to deploy from `main` and the `/docs` folder. If you use a custom domain, update the canonical and social URLs in [the site HTML](docs/index.html).
