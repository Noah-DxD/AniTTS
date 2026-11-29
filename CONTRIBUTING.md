# Contributing to AniTTS

Open an issue before starting a substantial change. Include the Android version, device family, engine, model revision and a minimal reproducer when relevant. Generic text and newly created fixtures work best for shared reports.

Read the [build guide](docs/BUILD.md) and run `:app:testDebugUnitTest` and `:benchmark:test`. Provide the pinned Fish tokenizer files to exercise the full host test suite. For Android TTS or native changes, include the device or emulator, ABI, and the checks you ran. Benchmark changes should state the prompt condition, warm-up, CPU configuration, timing boundary and output duration. Leave raw, identifying device reports in local storage.

Keep pull requests focused. Preserve runtime cancellation, local data compatibility and model verification behavior. When changing a dependency or a model pin, update the applicable license notices and distinguish CPU observations from any accelerator work.

Submit code and assets you have the right to contribute. Unless otherwise indicated in an agreed upstream notice, contributions are provided under this repository's Apache-2.0 license. Keep model weights, reference recordings, profile ZIPs, generated WAVs, personal data and signing material out of commits and issue attachments. See [third-party notices](THIRD_PARTY_NOTICES.md).
