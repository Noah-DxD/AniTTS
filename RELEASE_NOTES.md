# AniTTS v0.7.0

AniTTS adds an optional stateful CPU decoder for Fish Audio S1-mini. It decodes newly generated acoustic frames while carrying attention, convolution and overlap state forward. Fish S1-mini and its original CPU decoder remain the defaults. All five model packs remain selectable.

## In this release

- **Stateful Fish decoding.** Select Fish and choose **Settings → AI engine → Fish decoder → Stateful CPU decoder (experimental)**. The decoder uses your installed Fish model and existing reference conditioning. It keeps generated-audio and prepared-phrase caches separate for each decoder. Select **Original CPU decoder** to switch back.
- **Fish comparison diagnostics.** Saved comparison manifests include execution stages, PCM callback counts and estimated playback deficits alongside timing and memory. Comparison exports are stored locally and can include private audio.

## Galaxy S25 Ultra verification

The matched 320 m Japanese navigation instruction used the same reference, seed and eight CPU threads in both modes. Warm results are medians of three runs.

| Measurement | Original CPU | Stateful CPU |
| --- | ---: | ---: |
| Warm first PCM | 3.405 s | 3.649 s |
| Warm synthesis | 40.385 s | 34.809 s |
| Warm real-time factor | 9.45 | 8.15 |
| DAC graph time | 11.948 s | 7.155 s |
| Peak sampled PSS | 3.12 GiB | 2.84 GiB |

The stateful decoder cut median end-to-end generation by 13.8%. It took longer to produce the first PCM block, and both configurations can exhaust their playback buffer while generating more audio. All ten cold and warm WAVs from the five default configurations matched the v0.6 regression recordings byte for byte. Original and stateful Fish WAVs in the matched benchmark differed by at most one PCM16 count and gave the same Japanese ASR readback. A separate 189-frame device replay verified parity across the attention window rollover. [Methods, timings and limitations](https://github.com/Noah-DxD/AniTTS/blob/v0.7.0/docs/V0.7-FISH-ACCELERATION.md)

For one longer Japanese instruction with place names, warm synthesis fell from 115.030 to 79.316 s and DAC graph time fell from 40.171 to 14.549 s. The two waveforms matched within one PCM16 count. Both Japanese ASR readbacks had wording discrepancies.

Both Fish modes completed consecutive Android system TTS requests in airplane mode on recheck. The first stateful test had one follow-up timeout after partial PCM. The same sentence completed on recheck. Fish pronunciation and sustained playback still vary with the text and reference.

## Standalone hardware research

Strict QNN placement traces and QAIRT hardware profiles verified Hexagon V79 execution of three connected vocoder regions and a statically quantized transformer projection. The tested regions were slower than ORT CPU. The largest region had substantial waveform drift, and the original dynamic projection could not run with CPU fallback disabled. App inference stays on CPU. [Component results and reproduction](https://github.com/Noah-DxD/AniTTS/blob/v0.7.0/docs/FISH-HTP-REGIONS.md)

## Install or update

Download `AniTTS-v0.7.0-arm64-v8a.apk` and `SHA256SUMS.txt`. Verify the SHA-256 checksum, then open the APK or run `adb install -r AniTTS-v0.7.0-arm64-v8a.apk`. This release uses the same signing certificate as v0.6.0 and requires an ARM64 device running Android 10 or later. Model packs are installed separately. [Installation and setup](https://github.com/Noah-DxD/AniTTS/blob/v0.7.0/README.md#install-the-app-and-a-model) · [Model terms](https://github.com/Noah-DxD/AniTTS/blob/v0.7.0/THIRD_PARTY_NOTICES.md) · [Changelog](https://github.com/Noah-DxD/AniTTS/blob/v0.7.0/CHANGELOG.md)
