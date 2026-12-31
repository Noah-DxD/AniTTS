# AniTTS

An offline text-to-speech engine for Android that lets you create a voice from a short recording. You can use it in apps that support Android TTS, save speech as a WAV file or make a Japanese navigation voice pack.

**[Download the APK](https://github.com/Noah-DxD/AniTTS/releases/download/v1.0.0/AniTTS-v1.0.0-arm64-v8a.apk)** · [Installation guide](docs/SETUP.md) · [AniTTS Studio for Windows](https://github.com/Noah-DxD/AniTTS-Studio) · [Releases](https://github.com/Noah-DxD/AniTTS/releases)

## Why I built it

I wanted to hear a custom voice giving me directions in Japanese through Android Auto. Getting my phone to say “turn left” was the easy part. Getting it to say it *before* I passed the turn was a bit harder.

A lot of directions repeat, so I started generating them ahead of time. Now the phone can look up a recording and play it straight away. For common directions, a pack can include up to five different wordings so you don't hear the exact same line at every turn.

## Features

- Create a voice from an MP3 or WAV and a transcript of what the speaker said.
- Generate speech locally in Japanese, English or Dutch with Fish Audio. Pocket TTS and Qwen are also available for Japanese.
- Use AniTTS as your Android speech engine or export individual recordings.
- Build Japanese navigation packs, listen to each line and redo the ones that sound off.
- Play finished packs offline without loading a speech model. Choose how much storage to use and how often the wording changes.

## AniTTS Studio

You can make a voice pack on your phone, but generating a few thousand recordings takes a while. That's why I made [AniTTS Studio](https://github.com/Noah-DxD/AniTTS-Studio) for Windows.

Studio can generate a pack on the CPU or use an NVIDIA GPU with Irodori. Once you've reviewed the recordings, you only need to copy one `.anv` file to your phone. The models stay on the PC.

[Download Studio for Windows](https://github.com/Noah-DxD/AniTTS-Studio/releases/download/v0.3.0/AniTTS-Studio-Setup.exe) · [Make your first voice pack](docs/SETUP.md#make-a-library-on-windows)

## Google Maps and Android Auto

**Stock Google Maps can't play AniTTS voice packs.** I got the custom voice playing through the speakers of a 2021 Audi Q2 using a Galaxy S25 Ultra, wired Android Auto and a private build.

The [modified Maps client](https://github.com/Noah-DxD/CustomTTS-Gmaps/releases/tag/coverage11) is still private. That's why its download link shows a 404 if you don't have access. You can use AniTTS and Studio independently. I haven't verified the public 1.0.0 build in a car yet.

Only use voices you have permission to reproduce. Even a natural-sounding recording can get a direction or distance wrong. Review directions while parked and always follow road signs and traffic laws.

## Getting started

AniTTS runs on **Android 10 or later (ARM64)**. If you already have a voice pack, you can [import it directly](docs/SETUP.md#import-and-activate-an-offline-library). Otherwise, the [setup guide](docs/SETUP.md) walks you through making your first voice.

Upgrading from v0.9.1? Version 1.0 installs separately. [Move your voice profiles](docs/SETUP.md#moving-from-an-earlier-version) before removing the old app.

## Development

[Build from source](docs/BUILD.md) · [Engines and benchmarks](docs/ADVANCED.md) · [Voice pack format](docs/voice-library.md) · [Roadmap](ROADMAP.md) · [Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

## Special thanks

- **Maps integration** · [FangKampanat’s gmaps-patches](https://github.com/fangkampanat/gmaps-patches), [Morphe](https://github.com/MorpheApp/morphe-patches), [bearinmindcat](https://github.com/bearinmindcat/morphe-patches) and [JohninNL’s Dutch App Patches](https://codeberg.org/JohninNL/nl-morphe-patches)
- **Google services compatibility** · [microG](https://github.com/microg/GmsCore), [ReVanced GmsCore](https://github.com/ReVanced/GmsCore) and [Morphe microG, formerly MicroG-RE](https://github.com/MorpheApp/morphe-microg)
- **Android Auto testing** · [GitMag’s UnknownAuto](https://github.com/GitMag/UnknownAuto) and [Shizuku](https://github.com/RikkaApps/Shizuku)
- **Voices and models** · [Fish Audio](https://github.com/fishaudio/fish-speech), [crobs808](https://huggingface.co/crobs808/voicex-s1mini-onnx), [Aratako’s Irodori](https://huggingface.co/Aratako/Irodori-TTS-v5-Small), [Kyutai](https://github.com/kyutai-labs/pocket-tts), takuma104, BricksDisplay and [Qwen](https://github.com/QwenLM/Qwen3-TTS)
- **Speech generation and playback** · [ONNX Runtime](https://github.com/microsoft/onnxruntime), [codec.cpp](https://github.com/mybigday/codec.cpp), [llama.cpp](https://github.com/ggml-org/llama.cpp), [ggml](https://github.com/ggml-org/ggml), [Opus](https://github.com/xiph/opus) and the Kotlin contributors

## License

AniTTS is licensed under [Apache 2.0](LICENSE). The models and libraries have [their own licenses](THIRD_PARTY_NOTICES.md). Fish S1 Mini is for noncommercial use unless separately licensed. AniTTS is independent of Google and the projects listed above.
