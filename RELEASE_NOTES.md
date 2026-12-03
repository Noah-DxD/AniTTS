# AniTTS v0.6.0

AniTTS adds offline preparation for Japanese navigation phrases and a selectable Pocket TTS pack with a Q8 backbone and BF16 codec. Fish S1-mini remains the default. Pocket Q8 retains progressive playback, and the five app engines use CPU inference.

## In this release

- **Prepared navigation audio.** In **Settings → Prepare navigation phrases**, enter one exact Japanese instruction per line and choose the speech speed. Matching Android TTS requests replay locally stored PCM with the active engine and voice. The cache matches full text, voice, model revision, language and synthesis settings. Changed instructions use normal synthesis. Live requests take priority over background preparation.
- **Experimental Pocket Q8 + BF16 codec.** This separate 162 MB pack uses the existing pinned Q8 backbone and BF16 codec files. It has its own reference conditioning and cache identity. It buffers each utterance in full because progressive testing produced multi-second gaps.
- **Saved comparisons** include the mixed pack, its own audio and measurements, and the original reference recording. [Setup and comparison guide](https://github.com/Noah-DxD/AniTTS/blob/v0.6.0/README.md)

## Galaxy S25 Ultra results

These are matched Japanese navigation results from the app. Time to first PCM measures delivery to the callback. RTF is synthesis time divided by PCM duration.

| Backend | Warm first PCM | Warm synthesis | Warm RTF |
| --- | ---: | ---: | ---: |
| Fish S1-mini INT8 | 4.184 s | 43.745 s | 10.24 |
| Pocket Japanese Q8 | 230 ms | 3.853 s | 0.76 |
| Pocket Japanese BF16 | 9.521 s | 9.523 s | 1.92 |
| Pocket Q8 + BF16 codec | 4.046 s | 4.048 s | 0.82 |
| Qwen3-TTS 0.6B GGUF | 3.445 s | 33.420 s | 7.46 |

The mixed pack scored 0.7682 speaker cosine, versus 0.7052 for Q8 and 0.7786 for full BF16. All three Pocket runs recovered the distance and turn in the Japanese ASR check. The eight existing-engine WAVs reproduced their v0.5 counterparts byte for byte. A prepared Fish phrase reached first PCM in 9 ms and 3 ms on repeated airplane-mode Android TTS requests. A changed distance used normal Fish inference. [Measurements, methods and limitations](https://github.com/Noah-DxD/AniTTS/blob/v0.6.0/docs/V0.6-HARDWARE-ACCELERATION.md)

## Standalone hardware research

- **Irodori Q8 on Adreno Vulkan.** The default configuration crashed. Disabling FP16 and graph fusion yielded one finite request with first PCM at 5.742 s. The Japanese ASR readback did not recover the navigation distance and turn. [Irodori report](https://github.com/Noah-DxD/AniTTS/blob/v0.6.0/docs/IRODORI-V06.md)
- **Qualcomm Hexagon HTP.** Strict placement traces verified execution of the fixed Irodori decoder and one Fish convolution stage. The Fish stage took 14.11–15.14 ms warm on HTP versus 23.04–27.26 ms on CPU. The Irodori decoder ran slower on HTP. QNN GPU session creation failed on the tested convolution layouts. [Placement and component timings](https://github.com/Noah-DxD/AniTTS/blob/v0.6.0/experiments/qnn/README.md)
- **Stateful Fish decoder.** Combined attention and vocoder state reduced desktop decoder time from 8.894 to 4.981 s on real Japanese speech. The PCM matched within one count and the first block took longer. Fish uses the existing decoder in the app. [Stateful decoder report](https://github.com/Noah-DxD/AniTTS/blob/v0.6.0/docs/FISH-STATEFUL-OPTIMIZATION.md)

## Install or update

Download `AniTTS-v0.6.0-arm64-v8a.apk` and `SHA256SUMS.txt`. Verify the SHA-256 checksum, then open the APK or run `adb install -r AniTTS-v0.6.0-arm64-v8a.apk`. This release uses the same signing certificate as v0.5.0. Use an ARM64 device running Android 10 or later. Open **Anime Voice → Models** to download or import a pack separately. [Installation guide](https://github.com/Noah-DxD/AniTTS/blob/v0.6.0/README.md#install-the-app-and-a-model) · [Model terms](https://github.com/Noah-DxD/AniTTS/blob/v0.6.0/THIRD_PARTY_NOTICES.md) · [Changelog](https://github.com/Noah-DxD/AniTTS/blob/v0.6.0/CHANGELOG.md)

Q8 gave the shortest dynamic startup in the matched test. Prepared phrases can preserve the voice of a slower engine for exact requests. Expect audible startup and pronunciation to vary with the client, reference and wording.
