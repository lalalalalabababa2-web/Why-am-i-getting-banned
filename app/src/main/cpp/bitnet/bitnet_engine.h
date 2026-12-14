// A small text-only engine on bitnet.cpp (Microsoft's llama.cpp fork for 1.58-bit models).
// It has no JNI in it, so the desktop test runs exactly this code. One model at a time; every
// call but stop() comes from one thread.
#pragma once

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace bitnet_lite {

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
    int64_t seed = -1;
};

using ProgressFn = std::function<bool(float)>;              // false cancels the load
using PromptFn = std::function<void(int, int)>;             // tokens read, of how many
using TextFn = std::function<void(const std::string &, int)>;  // new text (whole characters), tokens written

// "" when the model loaded, else why not
std::string load(const std::string & path, int n_ctx, int n_threads, const ProgressFn & progress);

// what the app shows about the model: JSON in the main engine's format
std::string info_json();

// writes a reply to [msgs]; returns the outcome as JSON in the main engine's format
std::string chat(const std::vector<Msg> & msgs, const Params & p, const PromptFn & on_prompt, const TextFn & on_text);

void stop();
void reset();
void unload();

}  // namespace bitnet_lite
