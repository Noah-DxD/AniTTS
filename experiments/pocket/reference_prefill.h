#pragma once

#include "codec_audio_lm.h"
#include "llama.h"

#include <cstring>
#include <vector>

namespace animetts {

// One entry per native inference slot. The exact projected reference rows
// identify the prefix independently of filenames and profile edits.
class ReferencePrefill {
public:
    static bool eligible(const codec_audio_lm_completion& completion) {
        return completion.n_seq == 1 && completion.n_chunks == 3 && !completion.needs_prompt_hidden &&
            completion.n_embd == 1024 && completion.chunks[0].type == CODEC_AUDIO_LM_CHUNK_EMBD &&
            completion.chunks[0].n > 0 && completion.chunks[0].n <= 512 && completion.chunks[0].embd &&
            completion.chunks[1].type == CODEC_AUDIO_LM_CHUNK_TOKENS &&
            completion.chunks[2].type == CODEC_AUDIO_LM_CHUNK_EMBD && completion.chunks[2].n == 1;
    }

    int reuse(llama_context* context, const codec_audio_lm_completion& completion, bool enabled) {
        if (enabled) {
            const auto& chunk = completion.chunks[0];
            const size_t count = static_cast<size_t>(chunk.n) * completion.n_embd;
            auto memory = llama_get_memory(context);
            if (rows_.size() == count && std::memcmp(rows_.data(), chunk.embd, count * sizeof(float)) == 0 &&
                llama_memory_seq_pos_min(memory, 0) == 0 && llama_memory_seq_pos_max(memory, 0) >= chunk.n - 1 &&
                llama_memory_seq_rm(memory, 0, chunk.n, -1)) return chunk.n;
        }
        rows_.clear();
        return 0;
    }

    void store(const codec_audio_lm_chunk& chunk, int width) {
        rows_.assign(chunk.embd, chunk.embd + static_cast<size_t>(chunk.n) * width);
    }

private:
    std::vector<float> rows_;
};

}  // namespace animetts
