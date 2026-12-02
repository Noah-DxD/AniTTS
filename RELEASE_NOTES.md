# AniTTS v0.5.0

AniTTS runs Android text-to-speech offline on ARM64 devices with Android 10 or later. This release adds Pocket Japanese BF16 and expands the measurements saved with voice comparisons. Fish Audio S1-mini INT8 remains the default. Pocket Japanese Q8 and Qwen3-TTS 0.6B GGUF remain available.

## In this release

- **Experimental Pocket Japanese BF16.** Install a separate 236 MB pack with a six-layer BF16 backbone and BF16 codec, then select it under **Settings → AI engine**. BF16 uses its own voice conditioning and speech cache. It buffers each utterance in full because progressive synthesis fell behind playback in Galaxy testing. Pocket Q8 continues to use progressive playback for single-segment requests.
- **More detail in saved comparisons.** Cold and warm passes record model load, reference conditioning, PCM block count and the estimated gap for playback started immediately. You can listen to the original reference and generated WAVs, add listening ratings, and export a comparison ZIP.
- **Japanese comparison presets.** Run short turns, long directions with place names, conversation or expressive speech across the installed engines. [Comparison guide](https://github.com/Noah-DxD/AniTTS/blob/v0.5.0/README.md#compare-installed-voices)

## Galaxy S25 Ultra results

The four app backends ran the same Japanese navigation prompt on CPU with the same full reference, seed and app settings. First PCM measures delivery to the synthesis callback. RTF is synthesis time divided by PCM duration.

| Backend | Cold / warm first PCM | Warm synthesis | Warm RTF |
| --- | ---: | ---: | ---: |
| Fish S1-mini INT8 | 9.779 / 3.323 s | 39.284 s | 9.19 |
| Pocket Japanese Q8 | 549 / 333 ms | 2.986 s | 0.59 |
| Pocket Japanese BF16 | 15.305 / 7.627 s | 7.628 s | 1.54 |
| Qwen3-TTS 0.6B GGUF | 4.944 / 2.391 s | 29.246 s | 6.53 |

BF16 scored higher than Q8 on speaker cosine in all four app reference conditions. Q8 remains the faster option for navigation. In a separate airplane-mode test through an external Android TTS client, Q8 reached first PCM in 200 ms on a follow-up request. The six Fish, Q8 and Qwen WAVs from the matched app test reproduced the v0.4 baselines byte for byte. BF16 also passed offline Android TTS, cancellation, repeat caching, ZIP import, model download and independent removal. [Detailed measurements and methods](https://github.com/Noah-DxD/AniTTS/blob/v0.5.0/docs/V0.5-HIGH-QUALITY-ENGINES.md)

## Standalone research

- **Irodori Q8** enrolled a local WAV on the Galaxy and recovered the distance and turn in the Japanese ASR check. Warm CPU first PCM took 2.817 s at RTF 2.18. [Irodori experiment](https://github.com/Noah-DxD/AniTTS/blob/v0.5.0/docs/IRODORI-EXPERIMENT.md)
- **Fun-CosyVoice3 and VoxCPM2** were screened separately from the app. Fun-CosyVoice3 reached first PCM in 90.78 s in a short desktop test. VoxCPM2 reached first PCM in 52.345 s on a warm Galaxy pass. Japanese ASR missed key navigation words in these tests. [CosyVoice and VoxCPM experiments](https://github.com/Noah-DxD/AniTTS/blob/v0.5.0/docs/COSYVOICE-VOXCPM-EXPERIMENTS.md)
- **Fish DAC persistent attention** reduced one desktop decoder stage from 335 to 200 ms on real speech codes with output parity within one PCM16 count. The vocoder still took 7.855 s. Fish uses its existing CPU decoder in the app. [Fish DAC experiment](https://github.com/Noah-DxD/AniTTS/blob/v0.5.0/docs/FISH-STATEFUL-OPTIMIZATION.md)

## Install or update

Download `AniTTS-v0.5.0-arm64-v8a.apk` and `SHA256SUMS.txt` from the release assets. Verify the SHA-256 checksum, then open the APK or run `adb install -r AniTTS-v0.5.0-arm64-v8a.apk`. This APK uses the previous official release signing certificate for in-place updates. If your installed development APK uses a different signing key, export your voice profiles before uninstalling it. Uninstalling clears that installation's model packs and app data.

The APK includes the runtime libraries and model manifests. In **Anime Voice → Models**, download or import a pack separately. Once installation is complete, speech generation works offline. [Setup guide](https://github.com/Noah-DxD/AniTTS/blob/v0.5.0/README.md#install-the-app-and-a-model) · [Model terms and attribution](https://github.com/Noah-DxD/AniTTS/blob/v0.5.0/THIRD_PARTY_NOTICES.md)

## Limitations

All four backends use CPU inference. GPU and NPU execution remain unverified. Voice enrollment, buffering and the Android client can add latency before audible playback. Speaker cosine and ASR provide screening results. Listen to the generated speech to judge resemblance, naturalness and pronunciation for your own reference and prompts. [Version history](https://github.com/Noah-DxD/AniTTS/blob/v0.5.0/CHANGELOG.md)
