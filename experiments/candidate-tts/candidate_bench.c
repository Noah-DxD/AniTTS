#include <math.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <time.h>

#include "crispasr.h"
#include "crispasr_session.h"

typedef struct {
    FILE *file;
    double start_ms;
    double first_ms;
    double last_ms;
    uint32_t samples;
    int chunks;
    int final_seen;
    bool failed;
} request_stats;

static double now_ms(void) {
    struct timespec current;
    clock_gettime(CLOCK_MONOTONIC, &current);
    return current.tv_sec * 1000.0 + current.tv_nsec / 1000000.0;
}

static long peak_rss_kib(void) {
    struct rusage usage;
    return getrusage(RUSAGE_SELF, &usage) == 0 ? usage.ru_maxrss : -1;
}

static bool read_utf8(const char *path, char *buffer, size_t capacity) {
    FILE *file = fopen(path, "rb");
    if (!file) return false;
    size_t read = fread(buffer, 1, capacity - 1, file);
    bool valid = !ferror(file) && feof(file) && read > 0;
    fclose(file);
    while (read && (buffer[read - 1] == '\r' || buffer[read - 1] == '\n')) --read;
    buffer[read] = '\0';
    return valid && read > 0;
}

static bool write_wav_header(FILE *file, uint32_t samples, uint32_t rate) {
    const uint32_t riff_bytes = 36 + 2 * samples, fmt_size = 16, data_bytes = 2 * samples;
    const uint32_t bytes_per_second = rate * 2;
    const uint16_t pcm = 1, mono = 1, block_align = 2, bits = 16;
    return fseek(file, 0, SEEK_SET) == 0
        && fwrite("RIFF", 1, 4, file) == 4 && fwrite(&riff_bytes, 4, 1, file) == 1
        && fwrite("WAVEfmt ", 1, 8, file) == 8 && fwrite(&fmt_size, 4, 1, file) == 1
        && fwrite(&pcm, 2, 1, file) == 1 && fwrite(&mono, 2, 1, file) == 1
        && fwrite(&rate, 4, 1, file) == 1 && fwrite(&bytes_per_second, 4, 1, file) == 1
        && fwrite(&block_align, 2, 1, file) == 1 && fwrite(&bits, 2, 1, file) == 1
        && fwrite("data", 1, 4, file) == 4 && fwrite(&data_bytes, 4, 1, file) == 1;
}

static void on_pcm(const float *pcm, int count, int final, void *userdata) {
    request_stats *stats = userdata;
    if (!pcm || count <= 0 || stats->failed) return;
    stats->last_ms = now_ms() - stats->start_ms;
    if (stats->chunks == 0) stats->first_ms = stats->last_ms;
    ++stats->chunks;
    stats->final_seen = final;
    int16_t block[2048];
    for (int offset = 0; offset < count;) {
        int remaining = count - offset;
        int length = remaining < 2048 ? remaining : 2048;
        for (int sample = 0; sample < length; ++sample) {
            float value = pcm[offset + sample];
            if (!isfinite(value)) value = 0.0f;
            block[sample] = (int16_t)lrintf(fminf(fmaxf(value, -1.0f), 1.0f) * 32767.0f);
        }
        if (fwrite(block, sizeof(block[0]), length, stats->file) != (size_t)length) {
            stats->failed = true;
            return;
        }
        offset += length;
        stats->samples += (uint32_t)length;
    }
}

int main(int argc, char **argv) {
    if (argc != 10 || strcmp(argv[9], "--authorized-reference")) {
        fputs("usage: candidate_bench BACKEND MODEL REF_WAV REF_TXT PROMPT_TXT THREADS REPEATS WAV_PREFIX --authorized-reference\n", stderr);
        return 2;
    }
    const int threads = atoi(argv[6]);
    const int repeats = atoi(argv[7]);
    char transcript[16384], prompt[16384];
    if (threads < 1 || threads > 16 || repeats < 1 || repeats > 12 ||
        !read_utf8(argv[4], transcript, sizeof(transcript)) || !read_utf8(argv[5], prompt, sizeof(prompt))) {
        fputs("Invalid benchmark input\n", stderr);
        return 2;
    }
    crispasr_set_gpu_backend("cpu");
    const double open_started = now_ms();
    crispasr_session *session = crispasr_session_open_explicit(argv[2], argv[1], threads);
    const double load_ms = now_ms() - open_started;
    if (!session) {
        fputs("Failed to open benchmark model\n", stderr);
        return 3;
    }
    crispasr_session_set_source_language(session, "ja");
    crispasr_session_set_tts_reference_language(session, "ja");
    crispasr_session_accept_marking_responsibility(session, "Private AniTTS benchmark. AI-generated audio.");
    const double conditioning_started = now_ms();
    int status = crispasr_session_set_voice(session, argv[3], transcript);
    const double conditioning_ms = now_ms() - conditioning_started;
    const int rate = crispasr_session_output_sample_rate(session);
    // The ABI's is_custom_voice query identifies the Qwen3-TTS CustomVoice
    // checkpoint family. The reference setter's result applies to this WAV.
    printf("open backend=%s threads=%d rate=%d load_ms=%.2f conditioning_ms=%.2f voice_rc=%d process_peak_rss_kib=%ld\n",
           crispasr_session_backend(session), threads, rate, load_ms, conditioning_ms, status, peak_rss_kib());
    fflush(stdout);
    if (status != 0 || rate < 8000 || rate > 96000) {
        crispasr_session_close(session);
        return 4;
    }
    for (int index = 0; index < repeats; ++index) {
        char output[1024];
        int length = snprintf(output, sizeof(output), "%s-%d-AI-generated.wav", argv[8], index);
        if (length < 0 || (size_t)length >= sizeof(output)) {
            status = 5;
            break;
        }
        request_stats stats = {.file = fopen(output, "wb"), .first_ms = -1.0, .last_ms = -1.0};
        if (!stats.file) {
            perror("Open WAV");
            status = 5;
            break;
        }
        const int seed_result = crispasr_session_set_tts_seed(session, 42);
        bool header_ok = write_wav_header(stats.file, 0, (uint32_t)rate);
        stats.start_ms = now_ms();
        const int result = header_ok ? crispasr_session_synthesize_streaming(session, prompt, on_pcm, &stats) : -1;
        const double total_ms = now_ms() - stats.start_ms;
        if (result != 0 || stats.samples == 0 || stats.failed || !stats.final_seen || !header_ok ||
            !write_wav_header(stats.file, stats.samples, (uint32_t)rate)) status = 6;
        if (fclose(stats.file) != 0) status = 6;
        const double audio_ms = stats.samples * 1000.0 / rate;
        printf("request=%d seed_rc=%d synth_rc=%d first_pcm_ms=%.2f first_pcm_since_open_ms=%.2f last_pcm_ms=%.2f total_ms=%.2f audio_ms=%.2f rtf=%.4f pcm_callbacks=%d final=%d process_peak_rss_kib=%ld\n",
               index, seed_result, result, stats.first_ms, index == 0 && stats.first_ms >= 0.0 ?
               stats.start_ms - open_started + stats.first_ms : -1.0, stats.last_ms, total_ms, audio_ms,
               audio_ms > 0 ? total_ms / audio_ms : -1.0, stats.chunks, stats.final_seen, peak_rss_kib());
        fflush(stdout);
        if (status != 0) {
            fprintf(stderr, "Invalid synthesis output: %s\n", crispasr_session_last_synth_error(session));
            break;
        }
    }
    crispasr_session_close(session);
    return status;
}
