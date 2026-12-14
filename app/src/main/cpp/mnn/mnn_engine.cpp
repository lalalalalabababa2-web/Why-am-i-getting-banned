// Alibaba's MNN-LLM for models exported to MNN (a folder: config.json, llm.mnn, llm.mnn.weight,
// the tokenizer). What the model has read stays in its memory between replies: the next reply
// keeps the part of the conversation that is the same and reads only what is new. (Done here,
// not with MNN's own prompt cache, which divides by zero on Qwen3 follow-ups in 3.6.2.)
#include "mnn_engine.h"

#include <llm/llm.hpp>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <mutex>
#include <ostream>
#include <streambuf>

using MNN::Transformer::Llm;
using MNN::Transformer::LlmContext;
using MNN::Transformer::LlmStatus;

namespace mnn_lite {
namespace {

Llm * g_llm = nullptr;
std::string g_config, g_cache_dir, g_sampling;
int g_n_ctx = 4096, g_threads = 4;
bool g_gpu = false;
std::atomic<bool> g_stop{false};
std::vector<int> g_tokens;  // what MNN's memory holds, token by token

using clk = std::chrono::steady_clock;

double ms_since(clk::time_point t) {
    return std::chrono::duration<double, std::milli>(clk::now() - t).count();
}

std::string esc(const std::string & s) {
    std::string o;
    o.reserve(s.size() + 16);
    for (unsigned char c : s) {
        switch (c) {
            case '"': o += "\\\""; break;
            case '\\': o += "\\\\"; break;
            case '\n': o += "\\n"; break;
            case '\r': o += "\\r"; break;
            case '\t': o += "\\t"; break;
            default:
                if (c < 0x20) {
                    char b[8];
                    snprintf(b, sizeof b, "\\u%04x", c);
                    o += b;
                } else {
                    o += (char) c;
                }
        }
    }
    return o;
}

// the length of [s] up to its last whole UTF-8 character
size_t whole_utf8(const std::string & s) {
    size_t n = s.size();
    for (size_t back = 1; back <= 3 && back <= n; back++) {
        unsigned char c = (unsigned char) s[n - back];
        if ((c & 0xC0) == 0x80) continue;
        size_t need = (c & 0x80) == 0 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : (c & 0xF8) == 0xF0 ? 4 : 1;
        return back < need ? n - back : n;
    }
    return n;
}

// MNN writes each new piece of the reply to an ostream: this one hands it on
class Sink : public std::streambuf {
public:
    std::function<void(const char *, size_t)> fn;

protected:
    std::streamsize xsputn(const char * s, std::streamsize n) override {
        if (fn && n > 0) fn(s, (size_t) n);
        return n;
    }
    int overflow(int c) override {
        if (c != EOF && fn) {
            char ch = (char) c;
            fn(&ch, 1);
        }
        return c;
    }
};

LlmContext * context() { return const_cast<LlmContext *>(g_llm->getContext()); }

// MNN reads its sampling settings once, when the model loads
std::string sampling_json(const Params & p) {
    char b[512];
    if (p.temp <= 0.0f) {
        snprintf(b, sizeof b, "\"sampler_type\":\"greedy\"");
    } else {
        snprintf(b, sizeof b,
                 "\"sampler_type\":\"mixed\",\"mixed_samplers\":[\"penalty\",\"topK\",\"topP\",\"min_p\",\"temperature\"],"
                 "\"temperature\":%.3f,\"top_k\":%d,\"top_p\":%.3f,\"min_p\":%.3f,\"repetition_penalty\":%.3f",
                 p.temp, std::max(p.top_k, 1), std::min(std::max(p.top_p, 0.01f), 1.0f), std::max(p.min_p, 0.0f),
                 std::max(p.repeat, 1.0f));
    }
    return b;
}

std::string open(const std::string & sampling) {
    if (g_llm) {
        Llm::destroy(g_llm);
        g_llm = nullptr;
    }
    g_llm = Llm::createLLM(g_config);
    if (!g_llm) return "MNN could not read the model's config.json.";
    std::string cfg = "{\"thread_num\":" + std::to_string(g_threads) + ",\"backend_type\":\"" + (g_gpu ? "opencl" : "cpu") +
                      "\",\"precision\":\"low\",\"memory\":\"low\",\"reuse_kv\":true,\"tmp_path\":\"" +
                      esc(g_cache_dir) + "\"" + (sampling.empty() ? "" : "," + sampling) + "}";
    g_llm->set_config(cfg);
    if (!g_llm->load()) {
        Llm::destroy(g_llm);
        g_llm = nullptr;
        return "MNN could not load the model (a file missing or damaged, or not enough memory).";
    }
    // MNN's own template engine cannot run some newer chat templates and drops the messages
    // without a word; those models get plain ChatML (the format of every MNN model in the catalog)
    const std::string probe = "Probe 7151";
    MNN::Transformer::ChatMessages test = {{"system", probe + "s"}, {"user", probe + "u"}};
    const std::string shown = g_llm->apply_chat_template(test);
    if (shown.find(probe + "u") == std::string::npos || shown.find(probe + "s") == std::string::npos) {
        g_llm->set_config(
            "{\"jinja\":{\"chat_template\":\"{{- bos_token -}}{%- for m in messages -%}<|im_start|>{{ m.role }}\\n{{ m.content }}"
            "<|im_end|>\\n{%- endfor -%}{%- if add_generation_prompt -%}<|im_start|>assistant\\n{%- endif -%}\"}}");
    }
    g_sampling = sampling;
    g_tokens.clear();
    return "";
}

}  // namespace

std::string load(const std::string & config, int n_ctx, int n_threads, bool gpu, const std::string & cache_dir) {
    unload();
    g_config = config;
    g_n_ctx = std::max(n_ctx, 512);
    g_threads = std::max(n_threads, 1);
    g_gpu = gpu;
    g_cache_dir = cache_dir;
    return open(sampling_json(Params()));
}

std::string chat(const std::vector<Msg> & msgs_in, const Params & p, const PromptFn & on_prompt, const TextFn & on_text) {
    auto fail = [](const std::string & why) {
        return std::string("{\"ok\":false,\"content\":\"\",\"reasoning\":\"\",\"error\":\"") + esc(why) +
               "\",\"stats\":{\"stop_reason\":\"error\"}}";
    };
    if (!g_llm) return fail("No model is loaded.");
    g_stop = false;

    // new sampling settings: MNN takes them only at load, so the model opens again with them
    std::string sampling = sampling_json(p);
    if (sampling != g_sampling) {
        std::string err = open(sampling);
        if (!err.empty()) return fail(err);
    }
    g_llm->set_config(std::string("{\"jinja\":{\"context\":{\"enable_thinking\":") + (p.thinking ? "true" : "false") + "}}}");
    const auto t0 = clk::now();

    // leave room to write: the oldest turns go when the chat is longer than the memory holds
    MNN::Transformer::ChatMessages msgs;
    for (const auto & m : msgs_in) msgs.emplace_back(m.role, m.content);
    const int room = std::min(std::max(p.max_tokens, 64), g_n_ctx / 2);
    int dropped = 0;
    std::vector<int> full = g_llm->tokenizer_encode(g_llm->apply_chat_template(msgs));
    while ((int) full.size() > g_n_ctx - room) {
        auto first = std::find_if(msgs.begin(), msgs.end(), [](const auto & m) { return m.first != "system"; });
        if (first == msgs.end() || first + 1 >= msgs.end()) break;  // only the last message is left
        msgs.erase(first);
        dropped++;
        full = g_llm->tokenizer_encode(g_llm->apply_chat_template(msgs));
    }
    if (full.empty()) return fail("The model's chat format gave nothing to read.");
    const int n_prompt = (int) full.size();

    // keep what MNN already holds of this conversation; let the rest go and read only what is new
    if (g_tokens.size() != g_llm->getCurrentHistory()) {
        g_llm->reset();  // out of step (after an error): start clean
        g_tokens.clear();
    }
    size_t keep = 0;
    while (keep < g_tokens.size() && keep < full.size() && g_tokens[keep] == full[keep]) keep++;
    if (keep == full.size()) keep--;  // at least one token to read, for the first word's odds
    if (keep < g_tokens.size()) {
        if (keep == 0) g_llm->reset();
        else g_llm->eraseHistory(keep, 0);
        g_tokens.resize(keep);
    }
    std::vector<int> feed(full.begin() + keep, full.end());

    auto * ctx = context();
    ctx->status = LlmStatus::RUNNING;  // after a stop or an error MNN refuses to go on otherwise
    if (on_prompt) on_prompt((int) keep, n_prompt);

    std::string content, pending;
    double t_first = 0;
    Sink sink;
    sink.fn = [&](const char * s, size_t n) {
        if (t_first == 0) {
            t_first = ms_since(t0);
            if (on_prompt) on_prompt(n_prompt, n_prompt);
        }
        pending.append(s, n);
        size_t whole = whole_utf8(pending);
        if (whole == 0) return;
        std::string out = pending.substr(0, whole);
        pending.erase(0, whole);
        content += out;
        if (on_text) on_text(out, ctx->gen_seq_len);
    };
    std::ostream os(&sink);
    g_llm->response(feed, &os, "", p.max_tokens);
    if (!pending.empty()) content += pending;

    // what MNN's memory now holds: the prompt, then the words written (the last one sampled is
    // not read back in)
    {
        std::lock_guard<std::mutex> lock(ctx->mutex);
        g_tokens.insert(g_tokens.end(), feed.begin(), feed.end());
        g_tokens.insert(g_tokens.end(), ctx->output_tokens.begin(), ctx->output_tokens.end());
    }
    const size_t held = g_llm->getCurrentHistory();
    if (held <= g_tokens.size()) g_tokens.resize(held);
    else g_tokens.clear();  // cannot tell: the next reply starts clean (the check above)

    const int n_gen = ctx->gen_seq_len;
    std::string stop = "eos";
    if (g_stop || ctx->status == LlmStatus::USER_CANCEL) stop = "stopped";
    else if (ctx->status == LlmStatus::INTERNAL_ERROR) stop = "error";
    else if (ctx->status == LlmStatus::MAX_TOKENS_FINISHED || n_gen >= p.max_tokens) stop = "length";
    const int n_read = (int) feed.size(), reused = (int) keep, n_total = n_prompt;
    const double t_prompt = ctx->prefill_us / 1000.0, t_gen = ctx->decode_us / 1000.0;

    return std::string("{\"ok\":") + (stop == "error" ? "false" : "true") + ",\"content\":\"" + esc(content) +
           "\",\"reasoning\":\"\",\"error\":\"" + (stop == "error" ? "MNN stopped while writing." : "") +
           "\",\"stats\":{\"n_prompt\":" + std::to_string(n_total) + ",\"n_reused\":" + std::to_string(reused) +
           ",\"n_evaluated\":" + std::to_string(n_read) + ",\"n_generated\":" + std::to_string(n_gen) +
           ",\"t_prompt_ms\":" + std::to_string(t_prompt) + ",\"t_gen_ms\":" + std::to_string(t_gen) +
           ",\"t_first_ms\":" + std::to_string(t_first > 0 ? t_first : t_prompt) + ",\"n_dropped\":" + std::to_string(dropped) +
           ",\"stop_reason\":\"" + stop + "\"}}";
}

void stop() {
    g_stop = true;
    // MNN checks this between words
    if (g_llm) context()->status = LlmStatus::USER_CANCEL;
}

void reset() {
    if (g_llm) g_llm->reset();
}

void unload() {
    if (g_llm) Llm::destroy(g_llm);
    g_llm = nullptr;
    g_sampling.clear();
}

}  // namespace mnn_lite
