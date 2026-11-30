package dev.animetts.benchmark;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;

public final class FishDacValidation {
    private static final int BOOKS = 10;
    private static final int CHANNELS = 1024;
    private static final int HOP = 2048;
    private static final int HISTORY = 10;
    private static final int[] CHECKPOINTS = {8, 28, 68, 92};
    private static final int MAX_FRAMES = CHECKPOINTS[CHECKPOINTS.length - 1];
    private static final OrtEnvironment ENV = OrtEnvironment.getEnvironment();

    private record Run(float[] values, double ms) {}

    private static long[] indices(int realFrames, int inputFrames, int pad) {
        Random rng = new Random(20261130);
        long[] data = new long[BOOKS * inputFrames];
        for (int book = 0; book < BOOKS; ++book) {
            for (int frame = 0; frame < MAX_FRAMES; ++frame) {
                int code = rng.nextInt(book == 0 ? 4096 : 1024);
                if (frame < realFrames) data[book * inputFrames + frame] = code;
            }
            for (int frame = realFrames; frame < inputFrames; ++frame) {
                data[book * inputFrames + frame] = pad == 0 ? 0 : book == 0 ? 4095 : 1023;
            }
        }
        return data;
    }

    private static OrtSession session(Path path, int threads) throws Exception {
        try (OrtSession.SessionOptions opt = new OrtSession.SessionOptions()) {
            opt.setIntraOpNumThreads(threads);
            opt.setInterOpNumThreads(1);
            opt.addConfigEntry("session.intra_op.allow_spinning", "0");
            opt.addConfigEntry("session.inter_op.allow_spinning", "0");
            opt.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            opt.setMemoryPatternOptimization(false);
            opt.setCPUArenaAllocator(false);
            return ENV.createSession(path.toString(), opt);
        }
    }

    private static Run run(OrtSession session, Map<String, OnnxTensor> inputs, int expected) throws Exception {
        long start = System.nanoTime();
        try (OrtSession.Result result = session.run(inputs)) {
            double ms = (System.nanoTime() - start) / 1_000_000d;
            FloatBuffer buffer = ((OnnxTensor) result.get(0)).getFloatBuffer();
            if (buffer.remaining() != expected) throw new IllegalStateException("Unexpected output size");
            float[] values = new float[expected];
            buffer.get(values);
            return new Run(values, ms);
        }
    }

    private static Run runIndices(OrtSession session, int realFrames, int inputFrames, int pad, int width)
            throws Exception {
        try (OnnxTensor input = OnnxTensor.createTensor(ENV,
                LongBuffer.wrap(indices(realFrames, inputFrames, pad)), new long[]{1, BOOKS, inputFrames})) {
            return run(session, Map.of("indices", input), inputFrames * width);
        }
    }

    private static Run runTail(OrtSession tail, Run head, int frames, int startFrame) throws Exception {
        int length = frames - startFrame;
        float[] latents = new float[CHANNELS * length];
        for (int channel = 0; channel < CHANNELS; ++channel) {
            System.arraycopy(head.values, channel * frames + startFrame, latents, channel * length, length);
        }
        // The exported suffix reads only the shape of this input.
        try (OnnxTensor shape = OnnxTensor.createTensor(ENV, LongBuffer.wrap(new long[BOOKS * length]),
                     new long[]{1, BOOKS, length});
             OnnxTensor conditioned = OnnxTensor.createTensor(ENV, FloatBuffer.wrap(latents),
                     new long[]{1, CHANNELS, length})) {
            return run(tail, Map.of("indices", shape, "transpose_43", conditioned), length * HOP);
        }
    }

    private static String comparison(String stage, int frames, int inputFrames, Run attempt, int offset,
                                     Run reference, int referenceOffset) {
        double maxError = 0.0;
        int maxLsb = 0;
        int changed = 0;
        int samples = reference.values.length - referenceOffset;
        for (int i = 0; i < samples; ++i) {
            float expected = reference.values[referenceOffset + i];
            float actual = attempt.values[offset + i];
            if (!Float.isFinite(actual)) throw new IllegalStateException("Non-finite decoder output");
            maxError = Math.max(maxError, Math.abs(actual - expected));
            int delta = Math.abs(Math.round(actual * 32767.0f) - Math.round(expected * 32767.0f));
            if (delta != 0) ++changed;
            maxLsb = Math.max(maxLsb, delta);
        }
        return String.format(Locale.ROOT, "%s,%d,%d,%.3f,%d,%.9g,%d,%d",
                stage, frames, inputFrames, attempt.ms, samples, maxError, maxLsb, changed);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 4) throw new IllegalArgumentException("Expected model directory, output directory, bucket and thread count");
        validate(Path.of(args[0]), Path.of(args[1]), Integer.parseInt(args[2]),
                Integer.parseInt(args[3]), System.out::println, ignored -> {});
    }

    /** The arm hook brackets each session's preparation and graph calls for external PSS sampling. */
    public static void validate(Path model, Path output, int bucket, int threads, Consumer<String> log,
                                Consumer<String> arm) throws Exception {
        Map<Integer, Run> baseline = new LinkedHashMap<>();
        log.accept("stage,checkpoint,decoder_input_frames,graph_ms,compared_samples,peak_float_error,peak_lsb_error,changed_pcm16");
        arm.accept("original");
        try (OrtSession decoder = session(model.resolve("dac_decoder.onnx"), threads)) {
            for (int frames : CHECKPOINTS) {
                Run result = runIndices(decoder, frames, frames, 0, HOP);
                baseline.put(frames, result);
                log.accept(comparison("original", frames, frames, result, 0, result, 0));
            }
        }
        if (bucket > 0) {
            arm.accept("bucket");
            try (OrtSession fixed = session(output.resolve("bucket.onnx"), threads)) {
                for (int frames : CHECKPOINTS) {
                    if (frames > bucket) break;
                    log.accept(comparison("bucket_zero_pad", frames, bucket, runIndices(fixed, frames, bucket, 0, HOP),
                            0, baseline.get(frames), 0));
                    log.accept(comparison("bucket_high_pad", frames, bucket, runIndices(fixed, frames, bucket, 1, HOP),
                            0, baseline.get(frames), 0));
                }
            }
        }
        arm.accept("split");
        try (OrtSession head = session(output.resolve("head.onnx"), threads);
             OrtSession tail = session(output.resolve("tail.onnx"), threads)) {
            int emitted = 0;
            for (int frames : CHECKPOINTS) {
                int start = Math.max(0, emitted - HISTORY);
                Run conditioned = runIndices(head, frames, frames, 0, CHANNELS);
                log.accept(String.format(Locale.ROOT, "split_head,%d,%d,%.3f,,,,", frames, frames, conditioned.ms));
                Run piece = runTail(tail, conditioned, frames, start);
                log.accept(comparison("split_tail_10_history", frames, frames - start, piece, (emitted - start) * HOP,
                        baseline.get(frames), emitted * HOP));
                if (bucket > 0 && frames == MAX_FRAMES) {
                    Run shortHistory = runTail(tail, conditioned, frames, emitted);
                    log.accept(comparison("split_tail_zero_history", frames, frames - emitted, shortHistory, 0,
                            baseline.get(frames), emitted * HOP));
                }
                emitted = frames;
            }
        }
        arm.accept("");
    }
}
