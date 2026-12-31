# AniTTS 1.0.0

Make your Android phone read text aloud in a voice you choose, or play a library of recorded Japanese directions. You can make the recordings on your phone or on a Windows PC.

**[Download AniTTS for Android](https://github.com/Noah-DxD/AniTTS/releases/download/v1.0.0/AniTTS-v1.0.0-arm64-v8a.apk)** · [Step-by-step setup](docs/SETUP.md) · [AniTTS Studio for Windows](https://github.com/Noah-DxD/AniTTS-Studio) · [Release files and checksum](https://github.com/Noah-DxD/AniTTS/releases/tag/v1.0.0)

> **Before you download a model**
>
> Stock Google Maps cannot play AniTTS voices. The experimental Maps client is private. Without access, you can still create voices, play samples, export audio and use Android text-to-speech in compatible apps. You do not need a Maps client for any of those features.

## Start here

You need a 64-bit ARM phone running Android 10 or later. The Android download is about 90 MiB. No model or voice recordings are bundled.

1. On your phone, tap **Download AniTTS for Android** above.
2. Open **Files** or **My Files**, tap **Downloads**, then tap **AniTTS-v1.0.0-arm64-v8a.apk**.
3. Tap **Install**, then **Open**. If Android asks for permission, follow the [installation steps](docs/SETUP.md#install-on-your-phone). Keep Play Protect enabled.
4. Choose what you want to do below. You can switch modes later.

| I want to… | Start with |
| --- | --- |
| Hear my voice read a sentence | **Open Studio** on Android. [Make a voice and play a sentence](docs/SETUP.md#make-a-voice-on-your-phone). |
| Play a voice pack I already have | **Set up Navigation**. [Import the .anv file](docs/SETUP.md#import-and-activate-an-offline-library). No model download needed. |
| Make a navigation pack on my PC | [Download the Windows installer](https://github.com/Noah-DxD/AniTTS-Studio/releases/download/v0.3.0/AniTTS-Studio-Setup.exe). [Follow the Windows steps](docs/SETUP.md#make-a-library-on-windows). |
| Make a navigation pack with just my phone | **Open Studio**. [Generate and review recordings on Android](docs/SETUP.md#make-a-library-on-android). |
| Use AniTTS in another app | Stay in **Studio**. [Choose AniTTS as your Android speech engine](docs/SETUP.md#use-android-text-to-speech). |
| Connect a client I have access to | [Maps and Android Auto setup](docs/SETUP.md#maps-and-android-auto). |

**Coming from v0.9.1?** Keep the old app while you move your voices. Version 1.0 installs separately and starts with its own data. [How to transfer your profiles](docs/SETUP.md#moving-from-an-earlier-version).

## How the pieces fit together

**Studio on Android** turns text into speech. Give it a recording and the exact words spoken in that recording. You can type a new sentence, listen to it and save the result as a WAV file. Fish supports Japanese, English and Dutch in the app.

**[AniTTS Studio on Windows](https://github.com/Noah-DxD/AniTTS-Studio/releases/tag/v0.3.0)** makes Japanese navigation recordings in batches. Try four short previews before starting a large job. Listen, approve the clips you want and export a single **.anv** file. Copy just that file to your phone. The large models stay on the PC.

**Navigation on Android** plays the recordings offline. Open **Voices → Add from a file**, install the pack, then tap **Home → Play a sample**. You can choose a storage limit and rotate among available wordings. Navigation pauses general text-to-speech. Use **Settings → Switch to Studio** to turn it back on.

## Maps and Android Auto

A compatible client asks for a recording when it has a direction to read. If the library has no matching recording, the client handles the fallback. The app does not generate a missing direction while you drive.

The **Download Maps client (private)** button links to [CustomTTS-Gmaps](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/tag/coverage11). GitHub may show **404** unless your signed-in account has access. AniTTS does not grant access or include Google software. Installing the client does not guarantee that Android Auto will show it.

One tester confirmed custom voice playback in a 2021 Audi Q2 over wired Android Auto with a separate research build. The public 1.0.0 build has not been verified end to end in a car. [Test results and open questions](ROADMAP.md#physical-android-auto).

**Use voices with permission.** Quality and accuracy depend on the speech engine and reference audio. A natural-sounding clip can still say the wrong distance or turn. Review every instruction while parked. Follow signs, traffic laws and actual road conditions. Never rely on generated speech alone.

## Help and development

- [Installation, troubleshooting and rollback](docs/SETUP.md) · [Windows guide](https://github.com/Noah-DxD/AniTTS-Studio#readme)
- [Engines, HERE WeGo and performance](docs/ADVANCED.md) · [Library format](docs/voice-library.md) · [Build from source](docs/BUILD.md)
- [Roadmap](ROADMAP.md) · [Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) · [Report a problem](https://github.com/Noah-DxD/AniTTS/issues) · [Security](SECURITY.md)

## Special thanks

- [FangKampanat’s gmaps-patches](https://github.com/fangkampanat/gmaps-patches), [Morphe](https://github.com/MorpheApp/morphe-patches), [bearinmindcat](https://github.com/bearinmindcat/morphe-patches) and [JohninNL’s Dutch App Patches](https://codeberg.org/JohninNL/nl-morphe-patches) for the Maps and car integration work that informed the research client.
- [microG](https://github.com/microg/GmsCore), [ReVanced GmsCore](https://github.com/ReVanced/GmsCore) and [Morphe microG, formerly MicroG-RE](https://github.com/MorpheApp/morphe-microg) for their work on Google services compatibility.
- [GitMag’s UnknownAuto](https://github.com/GitMag/UnknownAuto) and [Shizuku](https://github.com/RikkaApps/Shizuku) for the community tools used in Android Auto testing. These are separate projects. Neither is required to use AniTTS or Studio.
- [Fish Audio](https://github.com/fishaudio/fish-speech), [crobs808](https://huggingface.co/crobs808/voicex-s1mini-onnx), [Aratako’s Irodori](https://huggingface.co/Aratako/Irodori-TTS-v5-Small), [Kyutai](https://github.com/kyutai-labs/pocket-tts), takuma104, BricksDisplay and [Qwen](https://github.com/QwenLM/Qwen3-TTS) for speech models and conversions.
- [ONNX Runtime](https://github.com/microsoft/onnxruntime), [codec.cpp](https://github.com/mybigday/codec.cpp), [llama.cpp](https://github.com/ggml-org/llama.cpp), [ggml](https://github.com/ggml-org/ggml), [Opus](https://github.com/xiph/opus) and the Kotlin contributors for the software behind generation and playback.

Original AniTTS code is [Apache-2.0](LICENSE). Models and other components have [separate terms](THIRD_PARTY_NOTICES.md). Fish S1 Mini is for noncommercial use unless separately licensed. AniTTS is independent of Google and the projects credited here.
