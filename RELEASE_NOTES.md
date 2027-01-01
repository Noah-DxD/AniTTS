# AniTTS 1.0.1 for Android

**[Download the Android APK](https://github.com/Noah-DxD/AniTTS/releases/download/v1.0.1/AniTTS-v1.0.1-arm64-v8a.apk)** · [Step-by-step guide](https://github.com/Noah-DxD/AniTTS/blob/v1.0.1/docs/SETUP.md) · [SHA-256 checksum](https://github.com/Noah-DxD/AniTTS/releases/download/v1.0.1/SHA256SUMS.txt)

**What's new** · The Maps download button now opens CustomTTS Setup. It includes MicroG RE and the Maps client. The setup app checks both packages and asks you to confirm each missing installation. The [standalone Maps APK](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/download/v1.1.0/CustomTTS-Gmaps-Coverage11.apk) remains available. Both downloads require access to the private Maps repository.

**Already on AniTTS 1.0.0?** Install this APK over it. Keep your existing voice packs and working Maps installation. You don't need to reinstall anything else.

Install on Android 10 or later, ARM64. Open the downloaded APK and tap **Install → Open**. Choose one of these paths.

- **Open Studio** to make a voice from a recording, generate speech locally or use Android text-to-speech. Download a model when prompted. Fish S1 Mini is for noncommercial use unless separately licensed.
- **Set up Navigation** to import a Japanese .anv voice library. Choose **Voices → Add from a file**, install it and tap **Home → Play a sample**. Playback needs no model. Adjust storage and wording variety in Settings.
- **[AniTTS Studio for Windows](https://github.com/Noah-DxD/AniTTS-Studio/releases/tag/v0.3.0)** can generate recordings on a PC. Download **AniTTS-Studio-Setup.exe** only, review the clips, then export an .anv file and copy it to your phone.

## Upgrading from v0.9.1

Keep your old app until you have [transferred your profiles](https://github.com/Noah-DxD/AniTTS/blob/v1.0.1/docs/SETUP.md#moving-from-an-earlier-version). Version 1.0 installs separately. The internal ID `dev.animetts.beta` is retained for release candidate compatibility. Private integration builds sharing the same provider may block installation. Keep a working private build intact.

## Maps access and safety

Stock Google Maps cannot play these libraries. The optional **Download Maps + microG** button links to a restricted GitHub asset. A 404 is expected without access. No Maps software, model weights or personal voices are bundled. Android Auto availability varies. A private research build played a custom voice over wired Android Auto in one car. The public release has not been verified end to end in a car.

Use voices only with permission. The engine and sample affect speech quality and accuracy. Review every recording while parked. Directions can be wrong, missing or late. Follow traffic laws, signs and actual conditions.

[Credits](https://github.com/Noah-DxD/AniTTS/tree/v1.0.1#special-thanks) · [Model and software terms](https://github.com/Noah-DxD/AniTTS/blob/v1.0.1/THIRD_PARTY_NOTICES.md) · [Report a problem](https://github.com/Noah-DxD/AniTTS/issues)
