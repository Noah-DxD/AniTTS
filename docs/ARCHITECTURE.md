# Architecture

Anime Voice exposes one Android TTS service. Fish Audio supplies Japanese, English and Dutch. The experimental Pocket TTS Japanese and Qwen3-TTS 0.6B backends currently expose Japanese. Each profile shares its recording and transcript across all three, with each engine maintaining its own conditioning. The ARM64 APK carries the runtimes and model manifests. Each weight pack installs and deletes separately.

## Synthesis request

1. Android binds to `AnimeTtsService` through the public TTS service intent. Clients can select the active profile alias or an individual profile/locale pair. Text stays in its original language.
2. The service hands the requested text, selected voice, locale, rate and cancellation state to the process-wide runtime. A serialized worker owns the selected backend. It closes the previous engine before opening a different one. The selected engine supplies PCM and its sample rate through a bounded queue. A completed audio-cache hit can satisfy a repeat request.
3. On a Fish cache miss, the runtime looks up the recording's DAC codes. Android MediaExtractor and MediaCodec decode compressed input. Fish averages PCM channels, resamples to 44,100 Hz when needed and peak-normalizes to 0.95. The reference encoder runs on a miss and its session is released after encoding.
4. Byte-level BPE uses the model's rank and special-token files. The S1 interleaved prompt contains the speaker marker, reference transcript, all ten reference codebooks, end marker, speaker marker and requested text. The benchmark can supply several transcript/code pairs in sequence.
5. Slow prefill processes the prompt. Sampling its semantic logits supplies codebook zero. Fast prefill consumes the slow hidden state, followed by nine fast decode steps for the residual codebooks. The fast cache restarts for each acoustic frame. Slow decode advances position and KV state across frames. The model end token terminates the utterance. The context limit is 4,096 positions.
6. The DAC decoder maps ten acoustic codebooks to mono float PCM. One acoustic frame represents 2,048 samples. The engine decodes growing prefixes and emits successive PCM16 suffixes. The exported decoder has no streaming-state input. This trades additional decoding work for earlier audio. The service applies the requested rate and chunks output to the client's maximum callback buffer size.
7. On stop, the service invalidates the request, terminates active ORT runs and checks cancellation again before writing PCM. For an explicitly configured backup, the deadline applies before the first audio. The backup selects a locally installed Google or Samsung voice, renders to a private temporary file and returns audio through the same client callback. The default backup setting is disabled.

The two GGUF engines reuse codec.cpp and a common JNI bridge. They decode references at 24,000 Hz using the recording's original amplitude. Pocket uses the pinned Japanese text preprocessing rules and audio-only reference conditioning. Qwen uses reference audio and the exact transcript for in-context conditioning. Both return 24,000 Hz mono PCM. Their separate conditioning files are keyed by model revision and recording hash. Qwen's key also includes the transcript hash.

The in-app benchmark uses the same runtime and bypasses completed-utterance caching and fallback. It runs the same target and profile through installed engines one by one, captures cold and warm output, and returns separate WAVs for local audition. An Android synthesis request can cancel an active benchmark.

## Graphs and hardware

The application follows Fish Speech commit `d3df50503b36314a964f66cac1af1e19e95bcfa3`. Its README identifies the S1-mini release and its content-sequence and dual-AR implementations match the model assets. The conversion revision is `d4190d8a5741586f4e4253ff358e8d5e90c33bb5`. The complete list of tensor names, types, symbolic dimensions, external weight locations and operators comes from the protobufs. [Pinned Fish Speech](https://github.com/fishaudio/fish-speech/tree/d3df50503b36314a964f66cac1af1e19e95bcfa3) · [Pinned conversion](https://huggingface.co/crobs808/voicex-s1mini-onnx/tree/d4190d8a5741586f4e4253ff358e8d5e90c33bb5/int8) · [Graph contracts](graph-contracts.json)

The Android AAR supplies Fish's native ORT CPU kernels. Session options select the number of intra-op threads, one inter-op thread and graph optimizations. Thread spinning is disabled during idle periods. Holding sessions open avoids repeatedly initializing weights. Fish runs on CPU in this build.

Inspection found 141 dynamic quantizers and 141 `MatMulInteger` nodes in **each** slow graph. Fast decode also contains 17 dynamic quantizers and 21 `MatMulInteger` nodes, despite the model card's broad description of the fast model as FP32. Slow and fast decode have variable past lengths. DAC uses dynamic lengths, `Trilu` and convolution, including six transposed convolutions in the decoder. The encoder uses opset 20 and the other graphs use opset 18.

QNN documents static-shape requirements. Its published operator list omits `MatMulInteger` and its HTP examples use QDQ quantization. The Adreno QNN GPU backend also inherits the shape restrictions. Registering QNN alone would not establish that these graphs ran on the accelerator. Evaluating a hybrid version would require fixed-shape subgraphs, vendor libraries, actual node-placement profiles and per-partition timing on the phone. Keep identical text and references when comparing CPU and hybrid outputs. [QNN model requirements and operator coverage](https://onnxruntime.ai/docs/execution-providers/QNN-ExecutionProvider.html) · [ORT Mobile](https://onnxruntime.ai/docs/get-started/with-mobile.html)

## Storage and privacy

Model installation stages files in app-private storage. A complete install checks the pinned byte counts and SHA-256 digests before promotion. ORT opens graph paths with the external data files beside them. App updates preserve this data. Clearing app data or uninstalling removes it.

Profiles and weights use Android's no-backup directory. On-device profile ZIPs carry the recording, transcript, optional image, settings and compatible cached tokens. The utterance cache keys include the model generation, voice, reference digest, transcript, exact text, language, rate and generation settings. Only explicitly initiated model downloads need the Internet permission. There is no account, telemetry, hosted inference or translation.

## Verification surfaces

The desktop Fish benchmark compiles the same Kotlin engine as Android with the matching desktop ORT library. The Android instrumentation matrix runs against the target app and its Android audio decoder. A separate client APK binds through `android.speech.tts.TextToSpeech` and checks discovery, selected voice, callback timing, WAV format and cancellation. The external client latency includes Binder and callback delivery. These timers measure PCM delivery to the client. [Android TTS service](https://developer.android.com/reference/android/speech/tts/TextToSpeechService) · [Synthesis callback contract](https://developer.android.com/reference/android/speech/tts/SynthesisCallback)
