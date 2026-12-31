# AniTTS v0.10.0 public beta for Android

**Download AniTTS-v0.10.0-beta-arm64-v8a.apk** and compare it with SHA256SUMS.txt. Requires Android 10 or later and ARM64. Open the APK and launch **AniTTS Beta**.

[Setup, Maps requirements and rollback](https://github.com/Noah-DxD/AniTTS/blob/main/docs/PUBLIC-BETA.md) · [Windows voice generator](https://github.com/Noah-DxD/AniTTS-Studio/releases/tag/v0.3.0) · [Licenses](https://github.com/Noah-DxD/AniTTS/blob/main/THIRD_PARTY_NOTICES.md)

## Choose how to use it

- **Navigation** plays prepared Japanese instructions without a model. Choose Voices → Add from a file, install a trusted .anv library and play a sample on Home. Settings controls storage and Simple, Varied or Rich playback.
- **Studio** creates voices, generates and reviews navigation recordings with Fish, and supports Android system TTS. Switch back to Studio to resume general synthesis.
- **Windows** users can generate an .anv with AniTTS Studio 0.3.0 and copy it to the phone. No voice pack or model weights are bundled.

## Before installing

This beta has a separate app ID and signing key. Keep your public v0.9.1 installation. Transfer personal voices by exporting profile ZIPs and importing them into the beta. Reimport navigation libraries separately. A private test build that registers the same navigation provider can prevent installation. Keep its data and use a separate device in that case.

## Experimental navigation

**Stock Google Maps cannot play these libraries.** Integration requires a separate compatible client, which is not distributed with this beta. Access is off by default. Allow only a trusted client in Navigation mode and keep its own fallback voice available. On a supported Android Auto setup, choose the compatible client explicitly.

Previous handset and Android Auto desktop simulations used a separate research client. The isolated A54 beta check verified import and decoding of one Windows-generated recording without model weights. A tester confirmed that the private build played a custom AniTTS voice through car speakers over wired Android Auto. Physical use of this beta, long sessions and end-to-end integration of this new beta identity with the client remain unverified.

Generated instructions can be wrong, missing or delayed. Listen to recordings before approving them. Follow signs, traffic laws and actual road conditions. Park safely before configuration and review.

Use only voices you have explicit permission to reproduce. Fish S1 Mini is offered for noncommercial use unless separately licensed. Protect profile ZIPs, recordings and history when reporting issues.
