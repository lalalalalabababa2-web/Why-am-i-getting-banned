// A small text-only engine on Alibaba's MNN-LLM. It has no JNI in it. One model at a time; every
// call but stop() comes from one thread.
#pragma once

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace mnn_lite {

struct Msg {
    std::string role;     // "system", "user" or "assistant"
    std::string content;
};

struct Params {
    float temp = 0.7f;
    float top_p = 0.95f;
    float min_p = 0.05f;
    float repeat = 1.0f;
    int top_k = 40;
    int max_tokens = 1024;
    bool thinking = false;
};

using PromptFn = std::function<void(int, int)>;               // tokens read, of how many
using TextFn = std::function<void(const std::string &, int)>;  // new text (whole characters), tokens written

// [config] is the model folder's config.json. "" when the model loaded, else why not.
std::string load(const std::string & config, int n_ctx, int n_threads, bool gpu, const std::string & cache_dir);

// writes a reply to [msgs]; returns the outcome as JSON in the main engine's format (the
// content still holds any <think> part: the app splits it off)
std::string chat(const std::vector<Msg> & msgs, const Params & p, const PromptFn & on_prompt, const TextFn & on_text);

void stop();
void reset();
void unload();

}  // namespace mnn_lite
