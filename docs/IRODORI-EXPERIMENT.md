# Irodori TTS v4.1 Small MeanFlow screening

Irodori uses a Japanese text encoder, a reference audio encoder, duration prediction and four MeanFlow steps. The tested GGUF bundles the text, speaker and codec weights. It takes a speaker condition from local recording audio and can reuse the resulting voice file across requests. The current native synthesizer generates the sentence's full speech latent before yielding audio. It can start delivering PCM after decoding an initial 480 ms window of that latent. The first PCM therefore still depends on sentence duration and the flow sampler. [Pinned native implementation and model guide](https://github.com/nyosegawa/speech.cpp/blob/244d2ac360a1ae01103818a1cf7414bf6081538d/docs/models/irodori-tts.md)

## Desktop test

The test ran `speech.cpp` v0.11.3 on a Ryzen 5 5600X using four CPU threads, seed 42 and `Irodori-TTS-866M-MF-v4.1-Q8_0.gguf`. The 1,207,133,984 byte model matched SHA-256 `2d161b0bbcd74f906f6b07e03d031075f8ae916db1b8bd4daf16cb37b451086a`. Its F16 and Q4_K counterparts occupy 1,920,321,792 and 863,926,048 bytes. These timings apply to the pinned Q8_0 pack. [Pinned model pack](https://huggingface.co/sakasegawa/Irodori-TTS-v4.1-Small-MF-GGUF/tree/9db7da1bec3d1069ef8e29732e0497be60c7b047)

The run used the same held-out navigation and expressive prompts as the AniTTS v0.4 comparison. It enrolled the authorized 6.60 s navigation and 8.35 s expressive cuts as individual conditions and also combined both cuts in recording order. A fresh enrollment of the navigation WAV took 19.48 s and produced a byte-identical copy of its previously cached 21,760 byte voice file. The expressive cache is 27,392 bytes and the combined cache is 48,512 bytes. Inference used these cached conditions and local weights, with update checks disabled. The input transcript is unnecessary for Irodori's reference encoder. The screen emitted 48 kHz mono 16-bit PCM in WAV files.

| Prompt | Reference condition | Model load (s) | First PCM after synthesis starts (s) | Synthesis time (s) | Audio (s) | RTF | Speaker cosine |
|---|---|---:|---:|---:|---:|---:|---:|
| Navigation | 6.60 s | 1.99 | 6.283 | 21.319 | 4.56 | 4.68 | 0.8480 |
| Navigation | Both cuts | 2.15 | 12.019 | 31.137 | 4.68 | 6.65 | 0.8619 |
| Expressive | 8.35 s | 5.68 | 9.405 | 43.665 | 6.36 | 6.87 | 0.8528 |
| Expressive | Both cuts | 3.67 | 9.236 | 32.947 | 6.24 | 5.28 | 0.8527 |

Each row covers one fresh process with its first synthesis request. The desktop ran other CPU workloads during the screen. The timings are useful for reproducing the screen and cannot isolate the effect of longer conditioning. RTF is synthesis seconds divided by emitted audio seconds. The CLI's `RTFx` field uses the reciprocal convention. First PCM timing excludes the separately reported model load and excludes playback-device buffering.

A same-process follow-up with two identical navigation requests measured model load at 1.83 s, first PCM at 5.832 s and 4.587 s, and synthesis at 21.008 s and 19.409 s respectively. Both outputs were 4.56 s, for RTF 4.61 and 4.26. The Windows process peaked at an observed 1.41 GiB working set.

SenseVoice recovered the requested 320 m and right-turn instruction from both navigation renders. It recovered the main expressive text in both renders and omitted its opening interjection in the transcription. Manual listening is needed to assess that interjection, together with naturalness, expression and whether the voice resembles the reference. The WeSpeaker ResNet34 cosine uses the full reference recording corresponding to the prompt, including for the combined condition. The screen saved the WAVs and the Japanese ASR report to ignored local storage.

A separate run used the same weights, cached navigation voice and prompt on an RTX 2060 with `--device Vulkan0`. Runtime model load was 8.69 s. The first request took 28.772 s to first PCM and 29.123 s to synthesize 4.56 s of audio. The second request in the same process took 139 ms to first PCM and 425 ms to synthesize 4.56 s of audio, for RTF 0.093. Initialization during the first request is a likely explanation for the gap and was not instrumented separately. Both GPU renders had identical PCM. The first render preserved the navigation distance and direction in ASR and scored 0.8547 against the matching full reference. This establishes warm Vulkan performance on the desktop GPU.

## Galaxy S25 Ultra standalone test

The pinned ARM64 CLI enrolled the authorized 6.60 s mono WAV on the device in 4.47 s, with six CPU threads. It loaded the pinned Q8 pack in 0.96 s and synthesized the same 320 m right-turn instruction twice from that cached condition. Both 48 kHz mono PCM outputs were 4.56 s and byte-identical.

| Pass | First PCM after synthesis starts | Synthesis time | RTF |
|---|---:|---:|---:|
| First request | 2.110 s | 10.772 s | 2.36 |
| Second request | 2.817 s | 9.957 s | 2.18 |

Observed peak RSS was 1,443,700 KiB (1.38 GiB). The battery changed 31.0 → 31.2 °C and the whole-device charge counter fell by 9.8 mAh across the two requests while connected over USB. Android thermal status remained 0. Local Japanese ASR recovered the distance, signal and right turn. The speaker cosine was 0.8500 against the corresponding full navigation recording. Irodori remains experimental outside the app because this CPU configuration missed both the first-audio and real-time targets. An Android accelerator would need its own device measurements and reference enrollment test.

## Reproduce the standalone test

Use the pinned runtime and model pack above. With an authorized local reference audio file, convert a short segment to a mono WAV and enroll it. A reference larger than the tested cuts requires its own latency and quality check.

```powershell
ffmpeg -nostdin -i authorized-reference.mp3 -t 6.60 -ac 1 -ar 48000 -c:a pcm_s16le reference-02.wav
$env:SPEECH_NO_UPDATE_CHECK = '1'
./speech.exe voice ./Irodori-TTS-866M-MF-v4.1-Q8_0.gguf ./reference-02.wav ./reference-02.voice.gguf --device cpu --threads 4
```

For combined conditioning, supply several WAV files in order before the output voice file. Save UTF-8 benchmark text with one request per line. Repeat the same line twice to compare the first and subsequent requests in one process. Pass the `.wav` itself to `--add-voice` to include enrollment in the run.

```powershell
$priorEncoding = $OutputEncoding
try {
    $OutputEncoding = [System.Text.UTF8Encoding]::new($false)
    Get-Content -Encoding utf8 -LiteralPath .\navigation.txt |
        ./speech.exe tts ./Irodori-TTS-866M-MF-v4.1-Q8_0.gguf --device cpu --threads 4 --add-voice sample=reference-02.voice.gguf --voice sample --language ja --seed 42 -v -o navigation.wav
} finally {
    $OutputEncoding = $priorEncoding
}
```

### Build the Android CLI

Use the [speech.cpp v0.11.3 source revision](https://github.com/nyosegawa/speech.cpp/tree/d4b53e6091d28e0f127e718aec06eaa433f407dd) with its [ggml fork revision](https://github.com/nyosegawa/ggml/tree/2e0321200c448d94b3528ff69e432125967a8430). Apply [the standalone CLI patch](../experiments/irodori/android-local-cli.patch) to the speech.cpp checkout. It disables the model download, updater and browser launcher subprocesses on Android, where the upstream code uses a process-spawn extension unavailable in the tested NDK. Inference and WAV enrollment use the upstream implementation.

```powershell
git -C $speechSource apply $localCliPatch
cmake -S $speechSource -B $androidBuild -G Ninja `
    "-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake" `
    -DCMAKE_BUILD_TYPE=Release -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 `
    -DANDROID_STL=c++_static -DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF `
    -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod -DGGML_OPENMP=OFF -DGGML_VULKAN=OFF
cmake --build $androidBuild --target speech-cli --parallel 4
```

Use the CLI from an ADB shell with an explicit local model and voice path. Record runtime output and the WAV header. A two-line input containing the same prompt reports first and subsequent requests in one process alongside separately reported model load.

```sh
SPEECH_NO_UPDATE_CHECK=1 ./speech tts ./model.gguf --device cpu --threads 6 \
    --add-voice sample=./reference-02.voice.gguf --voice sample --language ja \
    --seed 42 -v -o navigation.wav < navigation.txt
```

For peak resident memory and before/after battery and thermal readings, run [the benchmark wrapper](../experiments/irodori/benchmark-android.sh) in the staging directory using `sh benchmark-android.sh model.gguf reference-02.voice.gguf navigation.txt navigation.wav 6`. It samples the process high-water mark and reads device sensors. The battery result covers the whole device and may include USB charging.

Published desktop speed and quality claims for the original checkpoint describe a different build and set of weights. The community Android ONNX and QNN distributions need an independent test of their graph placement, reference input contract and parity with arbitrary WAV enrollment before their results can inform AniTTS integration. [Original checkpoint](https://huggingface.co/Aratako/Irodori-TTS-v4.1-Small-MF) · [Android candidate review](VOICE-ENGINE-CANDIDATES.md)
