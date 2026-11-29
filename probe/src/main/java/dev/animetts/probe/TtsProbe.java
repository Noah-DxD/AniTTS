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
            Voice voice = voices.stream().filter(v -> v.getName().equals(selected)).findFirst().orElseThrow(
                    () -> new IllegalStateException("Voice unavailable: " + selected + "; advertised " + voices));
            require(voice.getName().matches("(active|[0-9a-fA-F-]{36}):(ja-JP|en-US|nl-NL)"),
                    "Unexpected engine voice: " + voice.getName());
            require(!voice.isNetworkConnectionRequired() && engine.setVoice(voice) == TextToSpeech.SUCCESS,
                    "Could not select offline voice");
            report.putString("voice", voice.getName());
            String text = args.getString("text", "三百二十メートル先、次の信号を右折してください。");
            boolean cancel = "true".equalsIgnoreCase(args.getString("cancel", ""));
            String followup = args.getString("followup");
            if (followup != null) {
                require(!cancel, "Follow-up timing requires a completed first request");
                require(!followup.trim().isEmpty() && !followup.trim().equals(text.trim()),
                        "Follow-up text must be nonempty and different from the first request");
            }
            int timeout = Integer.parseInt(args.getString("timeout", "240"));
            int sampleRate = Integer.parseInt(args.getString("sampleRate", "44100"));
            File files = getTargetContext().getFilesDir();
            synthesize(engine, text, new File(files, "probe.wav"), cancel, timeout, sampleRate, "", report);
            if (followup != null) {
                synthesize(engine, followup, new File(files, "probe-followup.wav"), false, timeout, sampleRate, "followup_", report);
            }
            result = Activity.RESULT_OK;
        } catch (Exception e) {
            report.putString("failure", e.toString());
        } finally {
            if (engine != null) engine.shutdown();
            finish(result, report);
        }
    }

    private static void synthesize(TextToSpeech engine, String text, File wav, boolean cancel, int timeout, int sampleRate,
                                   String prefix, Bundle report) throws IOException, InterruptedException {
        String id = UUID.randomUUID().toString();
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<String> terminal = new AtomicReference<>("timeout");
        AtomicLong firstTime = new AtomicLong();
        long start = SystemClock.elapsedRealtime();
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) {}
            @Override public void onAudioAvailable(String utteranceId, byte[] data) {
                if (id.equals(utteranceId) && data.length > 0) {
                    firstTime.compareAndSet(0, SystemClock.elapsedRealtime());
                }
            }
            private void end(String other, String state) {
                if (id.equals(other)) {
                    terminal.set(state);
                    finished.countDown();
                }
            }
            @Override public void onDone(String other) { end(other, "done"); }
            @Override public void onError(String other) { end(other, "error"); }
            @Override public void onError(String other, int code) { end(other, "error " + code); }
            @Override public void onStop(String other, boolean interrupted) { end(other, "stopped"); }
        });
        Bundle request = new Bundle();
        request.putBoolean("dev.animetts.fishOnly", true);
        require(engine.synthesizeToFile(text, request, wav, id) == TextToSpeech.SUCCESS,
                "Platform rejected synthesis request");
        if (cancel) {
            SystemClock.sleep(100);
            require(engine.stop() == TextToSpeech.SUCCESS, "Stop was rejected");
        }
        require(finished.await(cancel ? 20 : Math.max(1, timeout), TimeUnit.SECONDS), prefix + "TTS timed out");
        report.putString(prefix + "callback", terminal.get());
        report.putLong(prefix + "total_ms", SystemClock.elapsedRealtime() - start);
        if (cancel) {
            require("stopped".equals(terminal.get()), "Expected onStop, got " + terminal.get());
            return;
        }
        require("done".equals(terminal.get()), prefix + "Synthesis ended with " + terminal.get());
        long firstPcm = firstTime.get();
        require(firstPcm != 0, prefix + "No PCM callback");
        report.putLong(prefix + "first_pcm_ms", firstPcm - start);
        try (RandomAccessFile audio = new RandomAccessFile(wav, "r")) {
            require(audio.length() > 44 && audio.readInt() == 0x52494646, prefix + "Empty or non-RIFF output");
            audio.seek(22);
            int channels = Short.reverseBytes(audio.readShort());
            int hz = Integer.reverseBytes(audio.readInt());
            require(channels == 1 && hz == sampleRate, prefix + "Unexpected audio format: " + channels + " / " + hz);
            report.putInt(prefix + "sample_rate", hz);
            report.putLong(prefix + "wav_bytes", audio.length());
        }
    }

    private static void require(boolean condition, String failure) {
        if (!condition) throw new IllegalStateException(failure);
    }
}
