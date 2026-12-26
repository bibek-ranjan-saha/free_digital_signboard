# Security

Report a suspected vulnerability privately using **Report a vulnerability** in the repository’s Security tab if private reporting is enabled. If it is unavailable, ask the maintainers for a private contact in a GitHub issue and leave technical details out of the issue.

## Trust model

Signboard is designed for a TV and a trusted operator on the same private Wi-Fi subnet. Physical access to the TV remote and the on-screen code is part of authorization. Choose a private place to pair if passersby can see the display. Keep the TV updated and use a supported browser.

- The app has no cleartext editing endpoint. HTTPS uses a freshly generated, self-signed certificate with the TV’s IPv4 address in its subject alternative name. The key stays in memory for the editing session.
- Verify the certificate’s entire SHA-256 fingerprint against the TV before proceeding through a browser warning. Without that comparison, a network attacker could impersonate the TV. If your browser cannot show the fingerprint, use a desktop browser that can. There is no CA certificate to install.
- An editing session expires after 20 minutes. Pairing uses a random 12-character code with eight attempts per session. Successful pairing issues a random bearer token that stays in browser memory and authorizes playlist and media operations. Reloading the browser requires opening a fresh edit session on the TV.
- Requests must address the precise TV origin. State-changing requests also require that same browser origin. The dashboard uses a restrictive Content Security Policy, no cross-origin API access, no remote assets, and no caching of credentials or content. Media is stored under server-assigned filenames with format, size, and quota checks.
- Android’s sandbox contains the media and playlist. The original uploaded media is decoded by the TV’s platform codecs. Only pair with operators you trust to upload media. Video and image checks screen file types and limits and leave full decoding to Android.

An attacker already on the Wi-Fi can still disrupt network traffic or exhaust pairing attempts. A paired controller can publish or delete content. The app does not provide fleet management, public links, or a dedicated kiosk device policy. Keep the editing port off Internet-facing routers and leave it closed when you are finished. Content remains readable to anyone in sight of the display.
