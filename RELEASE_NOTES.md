# AniTTS v0.4.0

Anime Voice runs Android text-to-speech offline on ARM64 devices with Android 10 or later. This release brings the v0.3 Pocket playback improvements and the v0.4 voice-comparison tools to the downloadable app. Fish Audio S1-mini INT8 remains the default engine. Pocket Japanese Q8 and Qwen3-TTS 0.6B GGUF remain selectable experimental engines.

## In this release

- **Sub-second first PCM for Pocket Q8 in the tested requests.** Progressive playback introduced in v0.3 starts delivering PCM before generation is complete for single-segment requests. On the Galaxy S25 Ultra, the v0.3 warm comparison delivered first PCM in 242 ms. The v0.4 match delivered it in 269 ms and synthesized at a 0.72 real-time factor. [v0.3 streaming measurements](https://github.com/Noah-DxD/AniTTS/blob/v0.4.0/docs/V0.3-INFERENCE-BENCHMARK.md) · [v0.4 Galaxy comparison](https://github.com/Noah-DxD/AniTTS/blob/v0.4.0/docs/V0.4-VOICE-QUALITY.md)
- **Saved voice comparisons.** Run the same prompt and reference through installed engines, then reopen the results to hear the original recording and each generated response. Rate speaker resemblance, naturalness, Japanese pronunciation and expression. Export an individual WAV or a comparison ZIP with the reference, generated WAVs, measurements and ratings. Saved comparisons stay in app-private storage until you export them.
- **Device measurements.** Comparison runs record first PCM, total synthesis time, real-time factor, peak process memory and available battery and thermal readings. The six verification WAVs matched their v0.3 counterparts byte for byte. [Benchmark methods and results](https://github.com/Noah-DxD/AniTTS/blob/v0.4.0/docs/V0.4-VOICE-QUALITY.md)

## Experimental research

- **Pocket BF16 and original 24-layer Pocket.** The full BF16 pack improved speaker similarity in seven of eight desktop reference conditions versus Q8. The original 24-layer model scored similarly on average but generated slower than real time on the desktop test. Both are research candidates outside this APK's installable packs. [Voice quality screening](https://github.com/Noah-DxD/AniTTS/blob/v0.4.0/docs/V0.4-VOICE-QUALITY.md)
- **Fish Audio DAC.** The split decoder reduced Galaxy CPU component time from 15.39 to 11.07 seconds with a maximum difference of one PCM16 count. Its first block arrived later, and the app continues to use the current decoder. [Fish component benchmark](https://github.com/Noah-DxD/AniTTS/blob/v0.4.0/docs/FISH-STATEFUL-OPTIMIZATION.md)
- **Alternative engines.** Kitten Ternary and other candidates were evaluated for quality and deployment feasibility. Kitten produced a Japanese clone on desktop in 144 seconds for five seconds of speech. These candidates remain outside the Android app. [Alternative engine research](https://github.com/Noah-DxD/AniTTS/blob/v0.4.0/docs/VOICE-ENGINE-CANDIDATES.md)

## Install or update

Download `AniTTS-v0.4.0-arm64-v8a.apk` and `SHA256SUMS.txt` from the release assets. Verify the APK checksum, then open the APK or run `adb install -r AniTTS-v0.4.0-arm64-v8a.apk`. Android requires a matching signing certificate for an in-place update. If your installed development APK uses another certificate, export your voice profiles first. Uninstalling clears locally installed models and app data.

The APK includes runtimes and model manifests. Each model pack installs separately under its own upstream terms. [Setup guide](https://github.com/Noah-DxD/AniTTS/blob/v0.4.0/README.md#install-the-app-and-a-model) · [Model terms and attribution](https://github.com/Noah-DxD/AniTTS/blob/v0.4.0/THIRD_PARTY_NOTICES.md)

## Limitations

All three engines use the CPU. GPU and NPU execution remain unverified. New voice enrollment can add seconds, and the first PCM callback precedes actual playback. Fish and Qwen generated slower than real time in the matched Galaxy comparison. Pronunciation, latency and voice quality vary with the reference, prompt, and device. Test numbers and turn directions before relying on synthesized navigation instructions.

[Version history](https://github.com/Noah-DxD/AniTTS/blob/v0.4.0/CHANGELOG.md)
