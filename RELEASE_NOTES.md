# AniTTS v0.9.0

AniTTS adds a dedicated **Navigation** page for preparing speech offline with your selected voice. Exact prepared instructions replay directly. Fish Audio and Qwen3-TTS also offer opt-in Japanese composition of cached clauses. The five existing model packs and inference options remain available.

## Prepare a navigation voice

- Choose the language, voice, and speech speed. For Japanese, select distance and maneuver categories or prepare a local street-name list in turn context. Import an exact instruction list for any language exposed by the selected engine.
- Start the preparation batch from the app. Live TTS takes priority. Completed audio remains available after pause or cancellation, and you can resume pending work with the same voice and settings. The app estimates remaining time and storage after it has generated some audio.
- **Hybrid navigation (experimental)** is off by default. It reuses compatible Japanese clauses only when their audio can be joined safely. Use **Preview named clauses** to generate and listen to pending names. Play and approve the specific recording under **Review cached names** before live Android TTS can use it in a composition.
- **Play as Android navigation** and **Play full AI synthesis** let you compare the same instruction. Keep the last recording as a WAV if you want to compare it later. If parsing, a needed clip, or the join is uncertain, the selected engine receives the full original instruction. [Navigation guide](https://github.com/Noah-DxD/AniTTS/blob/v0.9.0/docs/V0.9-HYBRID-NAVIGATION.md)

Prepared speech has a 64 MiB default budget. Learned speech has a separate 32 MiB default budget with least-recently-used eviction. Exact preparation checks a cooperative 90-second processing limit and a 30-second audio limit per item. Contextual preparation checks 45 seconds and 12 seconds of audio. Skipped clips stay eligible for a later retry.

## Galaxy S25 Ultra measurements

The preliminary Fish run used shared KV and the stateful DAC with eight CPU threads. Warm cache rows show the median and worst first-PCM callback time across three stationary requests.

| Request source | First PCM, median / worst |
| --- | ---: |
| Exact prepared phrase | 2 / 5 ms |
| Prepared phrase with recognized formatting variants | 4 / 8 ms |
| Fully cached fixed-clause composition | 5 / 5 ms |
| Cached named-clause composition in the preliminary probe | 9 / 9 ms |

Five prepared fixture items used about 0.93 MiB of PCM and took 37.677 s to prepare. In that probe, one previously unseen named clause spent 13.179 s in dynamic generation and reached first PCM in 13.187 s. The named measurements preceded the live review gate. Cache timings measure local playback preparation. The unseen-name case still had to run the selected model.

Automatic readback matched the requested meaning in the screened 320-metre cached composition and third-exit roundabout clip. It found wording discrepancies in another exact prepared recording and in the screened named composition and full-sentence control. These checks are a pronunciation screen. Use stationary playback and compare the spoken distances, names, and directions before relying on any prepared speech. [Measurements, methodology, and scope](https://github.com/Noah-DxD/AniTTS/blob/v0.9.0/docs/V0.9-HYBRID-NAVIGATION.md)

The independent Android TTS client passed offline exact and fixed-clause playback, pending-name fallback, cancellation and recovery. First PCM was 9, 2 and 2 ms for the exact cue, and 50, 5 and 4 ms for the fixed-clause turn. All ten cold and warm WAVs across the five original configurations matched v0.8. The 14-request mock route produced five complete-phrase hits, two fixed-clause hits and seven full-inference requests.

## Fish acceleration and Qwen research

The opt-in Fish vocoder CPU arena cut median full synthesis from 13.688 to 11.945 s in the matched Galaxy run. All 12 WAVs were byte-identical. Peak PSS increased by about 256 MiB. The option uses the existing weights and requires the stateful DAC. [Fish profile and full-synthesis results](https://github.com/Noah-DxD/AniTTS/blob/v0.9.0/docs/FISH-VOCODER-V09.md)

The Qwen preparation screen saved one of two clips and used full synthesis for the two attempted joins. The separate bounded-waveform replay preserved exact PCM on the desktop and reached its standalone process timeout on the Galaxy. The app's Qwen modes use their existing codec execution. [Navigation results](https://github.com/Noah-DxD/AniTTS/blob/v0.9.0/docs/V0.9-HYBRID-NAVIGATION.md#qwen-navigation-and-preparation) · [Qwen replay](https://github.com/Noah-DxD/AniTTS/blob/v0.9.0/docs/QWEN-V09-OVERLAP.md)

## Install or update

Download `AniTTS-v0.9.0-arm64-v8a.apk` and `SHA256SUMS.txt`. Verify the SHA-256 checksum, then open the APK or run `adb install -r AniTTS-v0.9.0-arm64-v8a.apk`. AniTTS requires an ARM64 device running Android 10 or later. Model packs are installed separately. [Setup](https://github.com/Noah-DxD/AniTTS/blob/v0.9.0/README.md#install-the-app-and-a-model) · [Model terms](https://github.com/Noah-DxD/AniTTS/blob/v0.9.0/THIRD_PARTY_NOTICES.md) · [Changelog](https://github.com/Noah-DxD/AniTTS/blob/v0.9.0/CHANGELOG.md)
