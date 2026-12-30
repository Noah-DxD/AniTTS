/* Only the fixed 20 ms, 96 kbit/s mono packets written by VoiceBatch.
 * Android handles the container. Every invocation owns a new decoder. */
#include <jni.h>
#include <opus.h>

JNIEXPORT jshortArray JNICALL
Java_dev_animetts_tts_OpusPackets_unpack(JNIEnv *env, jobject self, jobject source, jint packets) {
    (void) self;
    if (!source || packets < 1 || packets > 1502) return NULL;
    if ((*env)->GetDirectBufferCapacity(env, source) < (jlong)packets * 240) return NULL;
    const unsigned char *data = (*env)->GetDirectBufferAddress(env, source);
    if (!data) return NULL;
    int status;
    OpusDecoder *decoder = opus_decoder_create(48000, 1, &status);
    if (!decoder) return NULL;
    jshortArray output = (*env)->NewShortArray(env, packets * 960);
    if (output) {
        opus_int16 pcm[960];
        for (int i = 0; i < packets; i++) {
            const unsigned char *packet = data + i * 240;
            if (opus_packet_get_nb_channels(packet) != 1 ||
                opus_decode(decoder, packet, 240, pcm, 960, 0) != 960) {
                output = NULL;
                break;
            }
            (*env)->SetShortArrayRegion(env, output, i * 960, 960, pcm);
            if ((*env)->ExceptionCheck(env)) break;
        }
    }
    opus_decoder_destroy(decoder);
    return output;
}
