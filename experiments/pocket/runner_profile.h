#pragma once

namespace animetts {
enum class Phase { prompt, prefill, generation, finished };

// The standalone probe enables this hook. The JNI build compiles it out.
#ifdef ANIMETTS_RUNNER_PROFILE
void profile_phase(Phase phase);
int pocket_prefix_frames();
bool pocket_multiple_chunks();
bool pocket_reuse_voice_prefix();
bool offload_backbone();
int prefill_batch_cap();
#else
inline void profile_phase(Phase) {}
inline int pocket_prefix_frames() { return 4; }
inline bool pocket_multiple_chunks() { return true; }
#endif
}
