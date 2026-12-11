package dev.animetts.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Independent Android client. Contains no service implementation or inference library. */
public final class TtsProbe extends Instrumentation {
    private Bundle args;

    private record ProbeOptions(boolean trace, boolean bypassCache, boolean cancelAfterPcm,
                                boolean modularOnly, boolean navigationPreview,
                                int timeoutSeconds, int sampleRate) {}

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        args = arguments == null ? new Bundle() : arguments;
        start();
    }

    @Override public void onStart() {
        Bundle report = new Bundle();
        TextToSpeech engine = null;
        int result = Activity.RESULT_CANCELED;
        try {
            CountDownLatch bound = new CountDownLatch(1);
            AtomicReference<Integer> bindResult = new AtomicReference<>();
            engine = new TextToSpeech(getTargetContext(), status -> {
                bindResult.set(status);
                bound.countDown();
            }, "dev.animetts");
            require(bound.await(45, TimeUnit.SECONDS) && bindResult.get() == TextToSpeech.SUCCESS,
                    "Could not initialize Android TTS");
            require(engine.getEngines().stream().anyMatch(e -> "dev.animetts".equals(e.name)),
                    "Anime TTS service is missing");
            String wanted = args.getString("voice", "");
            Set<Voice> voices = engine.getVoices();
            require(voices != null && !voices.isEmpty(), "No available voice; install model and activate a profile");
            String defaultName = null;
            if (engine.setLanguage(Locale.JAPAN) >= TextToSpeech.LANG_AVAILABLE && engine.getVoice() != null)
                defaultName = engine.getVoice().getName();
            final String selected = wanted.isEmpty() ? defaultName : wanted;
            Voice voice = selectVoice(voices, selected);
            require(engine.setVoice(voice) == TextToSpeech.SUCCESS, "Could not select offline voice");
            report.putString("voice", voice.getName());
            String text = args.getString("text", "三百二十メートル先、次の信号を右折してください。");
            boolean cancel = flag("cancel");
            String followup = args.getString("followup");
            String alternate = args.getString("followupVoice");
            require(alternate == null || followup != null, "Follow-up voice requires follow-up text");
            Voice followupVoice = alternate == null ? voice : selectVoice(voices, alternate);
            if (followup != null) {
                require(!cancel, "Follow-up timing requires a completed first request");
                require(!followup.trim().isEmpty() && !followup.trim().equals(text.trim()),
                        "Follow-up text must be nonempty and different from the first request");
            }
            boolean cancelAfterPcm = flag("cancelAfterPcm");
            require(!cancelAfterPcm || cancel, "Cancel after PCM requires cancellation");
            int repetitions = Integer.parseInt(args.getString("repetitions", "1"));
            require(repetitions >= 1 && repetitions <= 12, "Repetitions must be from 1 to 12");
            ProbeOptions options = new ProbeOptions(flag("trace"), flag("bypassCache"), cancelAfterPcm,
                    flag("modularOnly"), flag("navigationPreview"),
                    Integer.parseInt(args.getString("timeout", "240")), Integer.parseInt(args.getString("sampleRate", "44100")));
            File files = getTargetContext().getFilesDir();
            String filename = args.getString("outputPrefix", "probe");
            require(filename.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,39}"), "Invalid output prefix");
            for (int pass = 1; pass <= repetitions; pass++) {
                String suffix = pass == 1 ? "" : "-" + pass;
                String prefix = pass == 1 ? "" : "repeat_" + pass + "_";
                if (pass > 1 && alternate != null) {
                    require(engine.setVoice(voice) == TextToSpeech.SUCCESS, "Could not restore first voice");
                }
                synthesize(engine, text, new File(files, filename + suffix + ".wav"), cancel, options, prefix, report);
                if (followup != null) {
                    if (alternate != null) {
                        require(engine.setVoice(followupVoice) == TextToSpeech.SUCCESS, "Could not select follow-up voice");
                    }
                    synthesize(engine, followup, new File(files, filename + "-followup" + suffix + ".wav"),
                            false, options, prefix + "followup_", report);
                }
            }
            result = Activity.RESULT_OK;
        } catch (Exception e) {
            report.putString("failure", e.toString());
        } finally {
            if (engine != null) engine.shutdown();
            finish(result, report);
        }
    }

    private boolean flag(String name) { return "true".equalsIgnoreCase(args.getString(name, "")); }

    private static Voice selectVoice(Set<Voice> voices, String name) {
        Voice voice = voices.stream().filter(v -> v.getName().equals(name)).findFirst().orElseThrow(
                () -> new IllegalStateException("Requested voice unavailable"));
        require(voice.getName().matches("(active|[0-9a-fA-F-]{36}):(ja-JP|en-US|nl-NL)"), "Unexpected engine voice");
        require(!voice.isNetworkConnectionRequired(), "Requested voice requires a network connection");
        return voice;
    }

    private static void synthesize(TextToSpeech engine, String text, File wav, boolean cancel, ProbeOptions options,
                                   String prefix, Bundle report) throws IOException, InterruptedException {
        String id = UUID.randomUUID().toString();
        CountDownLatch finished = new CountDownLatch(1);
        CountDownLatch pcmOrTerminal = new CountDownLatch(1);
        AtomicReference<String> terminal = new AtomicReference<>("timeout");
        AtomicLong firstTime = new AtomicLong();
        AtomicLong lastTime = new AtomicLong();
        AtomicLong terminalTime = new AtomicLong();
        AtomicLong pcmBytes = new AtomicLong();
        long start = SystemClock.elapsedRealtime();
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) {}
            @Override public void onAudioAvailable(String utteranceId, byte[] data) {
                if (id.equals(utteranceId) && data.length > 0) {
                    long now = SystemClock.elapsedRealtime();
                    firstTime.compareAndSet(0, now);
                    lastTime.accumulateAndGet(now, Math::max);
                    pcmBytes.addAndGet(data.length);
                    pcmOrTerminal.countDown();
                }
            }
            private void end(String other, String state) {
                if (id.equals(other) && terminalTime.compareAndSet(0, SystemClock.elapsedRealtime())) {
                    terminal.set(state);
                    finished.countDown();
                    pcmOrTerminal.countDown();
                }
            }
            @Override public void onDone(String other) { end(other, "done"); }
            @Override public void onError(String other) { end(other, "error"); }
            @Override public void onError(String other, int code) { end(other, "error " + code); }
            @Override public void onStop(String other, boolean interrupted) { end(other, "stopped"); }
        });
        Bundle request = new Bundle();
        request.putBoolean("dev.animetts.fishOnly", true);
        request.putBoolean("dev.animetts.trace", options.trace());
        request.putBoolean("dev.animetts.bypassCache", options.bypassCache());
        request.putBoolean("dev.animetts.modularOnly", options.modularOnly());
        request.putBoolean("dev.animetts.navigationPreview", options.navigationPreview());
        require(engine.synthesizeToFile(text, request, wav, id) == TextToSpeech.SUCCESS,
                "Platform rejected synthesis request");
        long cancelAt = 0;
        if (cancel) {
            if (options.cancelAfterPcm()) {
                pcmOrTerminal.await(Math.max(1, options.timeoutSeconds()), TimeUnit.SECONDS);
            } else SystemClock.sleep(100);
            if (terminalTime.get() == 0) {
                cancelAt = SystemClock.elapsedRealtime();
                require(engine.stop() == TextToSpeech.SUCCESS, "Stop was rejected");
            }
        }
        boolean completed = finished.await(cancel ? 20 : Math.max(1, options.timeoutSeconds()), TimeUnit.SECONDS);
        report.putString(prefix + "callback", completed ? terminal.get() : "timeout");
        report.putLong(prefix + "total_ms", SystemClock.elapsedRealtime() - start);
        report.putLong(prefix + "pcm_bytes", pcmBytes.get());
        long firstPcm = firstTime.get();
        if (firstPcm != 0) {
            report.putLong(prefix + "first_pcm_ms", firstPcm - start);
            report.putLong(prefix + "last_pcm_ms", lastTime.get() - start);
        }
        require(completed, prefix + "TTS timed out");
        if (cancel) {
            require(!options.cancelAfterPcm() || firstPcm != 0, prefix + "No PCM arrived before cancellation");
            require(cancelAt != 0, prefix + "Synthesis ended before cancellation with " + terminal.get());
            report.putLong(prefix + "cancel_to_callback_ms", terminalTime.get() - cancelAt);
            require("stopped".equals(terminal.get()), "Expected onStop, got " + terminal.get());
            return;
        }
        require("done".equals(terminal.get()), prefix + "Synthesis ended with " + terminal.get());
        require(firstPcm != 0, prefix + "No PCM callback");
        try (RandomAccessFile audio = new RandomAccessFile(wav, "r")) {
            require(audio.length() > 44 && audio.readInt() == 0x52494646, prefix + "Empty or non-RIFF output");
            audio.seek(22);
            int channels = Short.reverseBytes(audio.readShort());
            int hz = Integer.reverseBytes(audio.readInt());
            require(channels == 1 && hz == options.sampleRate(), prefix + "Unexpected audio format: " + channels + " / " + hz);
            report.putInt(prefix + "sample_rate", hz);
            report.putLong(prefix + "wav_bytes", audio.length());
        }
    }

    private static void require(boolean condition, String failure) {
        if (!condition) throw new IllegalStateException(failure);
    }
}
