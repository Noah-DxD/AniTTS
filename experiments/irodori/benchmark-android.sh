#!/system/bin/sh
# Run inside the standalone staging directory with an authorized local model and voice.
set -eu

if [ "$#" -lt 4 ] || [ "$#" -gt 5 ]; then
    echo "Usage: sh benchmark-android.sh MODEL.gguf VOICE.gguf PROMPTS.txt OUTPUT.wav [THREADS]" >&2
    exit 2
fi

model=$1
voice=$2
prompts=$3
output=$4
threads=${5:-6}

sensors() {
    echo "$1"
    dumpsys battery | grep -E '^  (level:|temperature:|Charge counter:)' || true
    dumpsys thermalservice | grep -m 1 'Thermal Status:' || true
}

sensors 'Before synthesis'
SPEECH_NO_UPDATE_CHECK=1 ./speech tts "$model" --device cpu --threads "$threads" \
    --add-voice "sample=$voice" --voice sample --language ja --seed 42 -v \
    -o "$output" < "$prompts" &
child=$!
trap 'kill "$child" 2>/dev/null || true' INT TERM
peak=0
while kill -0 "$child" 2>/dev/null; do
    rss=$(awk '$1 == "VmHWM:" { print $2 }' "/proc/$child/status" 2>/dev/null) || break
    if [ "${rss:-0}" -gt "$peak" ]; then
        peak=$rss
    fi
    sleep 0.1
done

status=0
wait "$child" || status=$?
trap - INT TERM
if [ "$peak" -gt 0 ]; then
    echo "Observed peak RSS: $peak KiB"
else
    echo 'Observed peak RSS: unavailable'
fi
sensors 'After synthesis'
exit "$status"
