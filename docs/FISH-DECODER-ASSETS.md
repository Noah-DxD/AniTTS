# Incremental Fish DAC graph assets

The stateful decoder uses two ONNX graph templates derived from the [pinned S1-mini INT8 export](https://huggingface.co/crobs808/voicex-s1mini-onnx/tree/d4190d8a5741586f4e4253ff358e8d5e90c33bb5/int8). The templates carry graph structure, tensor names and shapes, slice indices, and fixed arithmetic constants. All learned parameter bytes are read from the locally installed Fish model. The [existing model terms and attributions](../THIRD_PARTY_NOTICES.md) apply to the derived graph templates as CC BY-NC-SA 4.0 adaptations. Credit Fish Audio and crobs808 for the model and conversion.

The asset builder replaces home-directory prefixes in export stack traces with a generic build path before hashing the templates. The graph operations, external tensor references and model revision are unchanged.

## Installed file contract

The APK asset directory `fish-dac/` contains a manifest and two ONNX protobufs with the extension `.pb`. Android copies the verified assets to the installed model directory under these names.

| Asset | Installed filename | Bytes |
| --- | --- | ---: |
| `head-kv.pb` | `head-kv.onnx` | 1,309,687 |
| `vocoder-state.pb` | `vocoder-state.onnx` | 1,041,602 |

Most tensors use the original pinned offsets in the adjacent `dac_decoder.onnx.data`. The last convolution bias is the one learned inline parameter in the source graph. The generated vocoder reads its four bytes directly through an external-data pointer into the adjacent original `dac_decoder.onnx` protobuf. This avoids copying model weights into the APK or creating a second decoder weight file on the device.

## Runtime shape contract

- The attention graph accepts INT64 acoustic codes `indices[1,10,T]`, absolute INT64 `positions[T]`, and a Boolean `causal_window[1,1,T,P+T]` for `T` new frames and `P` retained frames. For query position `q`, the permitted key range is `q−127 … q`, restricted to available frames. Keys use `[1,16,64,P]` and values use `[1,16,P,64]` across eight layers. Outputs `present_key_0 … 7` and `present_value_0 … 7` contain the last 128 positions at most. The first call uses zero-length past tensors.
- The vocoder accepts the attention output `transpose_43[1,1024,T]` and 20 fixed-shape FLOAT layer states. Its `tanh` output contains exactly `2048 × T` samples of new audio, followed by updated state tensors. The per-layer inputs start at zero for each utterance segment. State names and dimensions can be read from the model input metadata. The shape and state order follow the [vocoder graph transformation](../tools/fish_dac_vocoder.py).

## Reproduce the assets

Use the existing pinned Fish pack and the desktop experiment environment. The checked assets were generated with Python 3.11, ONNX 1.20.0, ONNX Runtime 1.27.0, and NumPy 2.4.6. The generator verifies the original graph and weight hashes, the range and name of each external tensor, the whitelist of inline float constants, and the absence of tensor and subgraph attributes. The output manifest associates each graph with its SHA-256 and exact length. [Generator](../tools/build_fish_decoder_assets.py) · [Manifest](../app/src/main/assets/fish-dac/manifest.json)

```powershell
python tools/build_fish_decoder_assets.py .work/model .work/fish-dac-assets
python tools/build_fish_decoder_assets.py .work/model app/src/main/assets/fish-dac --verify
```

In the desktop CPU deployment check, ONNX Runtime opened the materialized files alongside the pinned decoder and sidecar. A saved 96-frame Japanese sequence and a 162-frame rollover stress sequence built from real captured codes each matched the original decoder within one PCM16 count across their full waveforms. The rollover run used varied boundaries including consecutive checkpoints at 128 and 129 frames. The original 96-frame comparison used 196,608 samples, and the rollover comparison used 331,776 samples. These tests exercise graph deployment and numerical parity. [Original stateful decoder experiments](FISH-STATEFUL-OPTIMIZATION.md)
