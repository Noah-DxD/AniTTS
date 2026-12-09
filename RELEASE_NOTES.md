# AniTTS v0.8.0

AniTTS adds opt-in CPU acceleration for Fish Audio S1-mini and Qwen3-TTS. Fish S1-mini with its original transformer and decoder is the default. All five model packs are available.

## In this release

- **Fish shared-KV transformer.** Select Fish and choose **Settings → AI engine → Fish transformer → Shared KV CPU transformer (experimental)**. You can combine it with either Fish decoder. It shares the installed INT8 weights and reference conditioning.
- **Qwen causal stream.** Select Qwen and choose **Settings → AI engine → Qwen streaming → Causal CPU stream (experimental)**. It starts waveform decoding at four frames and reduces repeat prefix decoding later in the request.
- **Android TTS reliability.** The service catches missing worker completion and a cancellation race. Debug probes record synthesis progress and callback counts without recording request text or audio. New comparison manifests also include process CPU time.

## Galaxy S25 Ultra results

Warm results are medians of three app runs on the same Japanese navigation prompt, reference and seed. Both Fish rows use the stateful DAC.

| Configuration | Warm first PCM | Warm synthesis | Real-time factor |
| --- | ---: | ---: | ---: |
| Fish original transformer | 3.528 s | 34.364 s | 8.04 |
| Fish shared-KV transformer | 2.935 s | 14.794 s | 3.46 |
| Qwen original stream | 2.955 s | 30.681 s | 6.85 |
| Qwen causal stream | 2.242 s | 24.114 s | 5.38 |

Fish slow decode fell from 22.265 to 2.480 s. The paired Fish WAVs were byte-identical. Qwen's native comparison preserved every acoustic code, with small PCM changes at the altered chunk boundaries. Both Qwen variants had the same Japanese ASR readback, which differed from the requested wording. Warm first PCM reached 0.767 s on one short Fish test after separate reference warm-up. Both faster modes still generate slower than real time on the matched navigation prompt. [Full app, stage and quality measurements](https://github.com/Noah-DxD/AniTTS/blob/v0.8.0/docs/V0.8-TRANSFORMER-ACCELERATION.md)

All ten cold and warm WAVs for the five default configurations matched v0.7 byte for byte. The combined build passed airplane-mode Android TTS checks for both faster modes, including Fish cancellation after partial PCM, recovery and process restart. [Live TTS tests](https://github.com/Noah-DxD/AniTTS/blob/v0.8.0/docs/FISH-LIVE-RELIABILITY.md)

## Research results

Fish's blockwise INT4 projection ran slower and diverged from INT8. Restricting the logits projection reproduced the original speech and showed no end-to-end speedup in its profiled test. Qwen final-tail reuse saved no decoder calls on normal EOS. The app uses the original weight packs and CPU inference. [Fish operator and quantization results](https://github.com/Noah-DxD/AniTTS/blob/v0.8.0/docs/V0.8-TRANSFORMER-ACCELERATION.md#slow-decode-operator-and-layer-profiling) · [Qwen native decoder profile](https://github.com/Noah-DxD/AniTTS/blob/v0.8.0/docs/QWEN-V08-DECODER.md)

## Install or update

Download `AniTTS-v0.8.0-arm64-v8a.apk` and `SHA256SUMS.txt`. Verify the SHA-256 checksum, then open the APK or run `adb install -r AniTTS-v0.8.0-arm64-v8a.apk`. This release uses the same signing certificate as v0.7.0 and requires an ARM64 device running Android 10 or later. Model packs are installed separately. [Setup](https://github.com/Noah-DxD/AniTTS/blob/v0.8.0/README.md#install-the-app-and-a-model) · [Model terms](https://github.com/Noah-DxD/AniTTS/blob/v0.8.0/THIRD_PARTY_NOTICES.md) · [Changelog](https://github.com/Noah-DxD/AniTTS/blob/v0.8.0/CHANGELOG.md)
