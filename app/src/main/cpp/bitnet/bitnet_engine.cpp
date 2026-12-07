// bitnet.cpp's fork of llama.cpp keeps the llama.cpp API of late 2024, so this is written
// against that (llama_load_model_from_file, llama_kv_cache_seq_rm, ...), not the main engine's.
#include "bitnet_engine.h"

#include "llama.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <mutex>
#include <random>

namespace bitnet_lite {
namespace {

llama_model * g_model = nullptr;
llama_context * g_ctx = nullptr;
std::vector<llama_token> g_cache;  // the tokens in the model's memory, in order
std::atomic<bool> g_stop{false};
int g_threads = 0;
int g_n_ctx = 0;
std::string g_path;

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
    // look back at most 3 bytes for the start of a character that is not complete yet
    for (size_t back = 1; back <= 3 && back <= n; back++) {
        unsigned char c = (unsigned char) s[n - back];
        if ((c & 0xC0) == 0x80) continue;  // a continuation byte
        size_t need = (c & 0x80) == 0 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : (c & 0xF8) == 0xF0 ? 4 : 1;
        return back < need ? n - back : n;
    }
    return n;
}

void quiet_log(ggml_log_level level, const char * text, void *) {
    if (level == GGML_LOG_LEVEL_ERROR) fputs(text, stderr);
}

std::string piece(llama_token t, bool special) {
    char buf[256];
    int n = llama_token_to_piece(g_model, t, buf, sizeof buf, 0, special);
    if (n < 0) {
        std::string big(-n, '\0');
        n = llama_token_to_piece(g_model, t, big.data(), (int32_t) big.size(), 0, special);
        return n > 0 ? big.substr(0, n) : std::string();
    }
    return std::string(buf, n);
}

// the conversation in the model's own format; for a template this old fork does not know, the
// two formats these models use
std::string render(const std::vector<Msg> & msgs) {
    std::vector<llama_chat_message> cm;
    cm.reserve(msgs.size());
    for (const auto & m : msgs) cm.push_back({m.role.c_str(), m.content.c_str()});
    std::vector<char> buf(8192);
    int n = llama_chat_apply_template(g_model, nullptr, cm.data(), cm.size(), true, buf.data(), (int32_t) buf.size());
    if (n > (int) buf.size()) {
        buf.resize(n + 1);
        n = llama_chat_apply_template(g_model, nullptr, cm.data(), cm.size(), true, buf.data(), (int32_t) buf.size());
    }
    if (n >= 0) return std::string(buf.data(), n);

    char tmpl[4096] = {0};
    llama_model_meta_val_str(g_model, "tokenizer.chat_template", tmpl, sizeof tmpl);
    std::string t(tmpl);
    std::string out;
    if (t.find("<|assistant|>") != std::string::npos) {  // Falcon 3 and Falcon-E
        for (const auto & m : msgs) out += "<|" + m.role + "|>\n" + m.content + "\n";
        out += "<|assistant|>\n";
    } else {
        for (const auto & m : msgs) out += "<|im_start|>" + m.role + "\n" + m.content + "<|im_end|>\n";
        out += "<|im_start|>assistant\n";
    }
    return out;
}

std::vector<llama_token> tokenize(const std::string & text) {
    // the template may already begin with the start token
    bool add_bos = llama_add_bos_token(g_model);
    if (add_bos) {
        std::string bos = piece(llama_token_bos(g_model), true);
        if (!bos.empty() && text.compare(0, bos.size(), bos) == 0) add_bos = false;
    }
    std::vector<llama_token> t(text.size() + 8);
    int n = llama_tokenize(g_model, text.data(), (int32_t) text.size(), t.data(), (int32_t) t.size(), add_bos, true);
    if (n < 0) {
        t.resize(-n);
        n = llama_tokenize(g_model, text.data(), (int32_t) text.size(), t.data(), (int32_t) t.size(), add_bos, true);
    }
    t.resize(std::max(n, 0));
    return t;
}

}  // namespace

std::string load(const std::string & path, int n_ctx, int n_threads, const ProgressFn & progress) {
    static std::once_flag once;
    std::call_once(once, [] {
        llama_log_set(quiet_log, nullptr);
        llama_backend_init();
    });
    unload();
    auto mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_mmap = true;
    mp.progress_callback = [](float p, void * u) -> bool {
        const auto * fn = static_cast<const ProgressFn *>(u);
        return !*fn || (*fn)(p);
    };
    mp.progress_callback_user_data = (void *) &progress;
    g_model = llama_load_model_from_file(path.c_str(), mp);
    if (!g_model) return "bitnet.cpp could not read this model (is it a BitNet I2_S file?).";

    int train = llama_n_ctx_train(g_model);
    g_n_ctx = std::max(256, train > 0 ? std::min(n_ctx, train) : n_ctx);
    g_threads = std::max(1, n_threads);
    auto cp = llama_context_default_params();
    cp.n_ctx = g_n_ctx;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = g_threads;
    cp.n_threads_batch = g_threads;
    cp.no_perf = true;
    g_ctx = llama_new_context_with_model(g_model, cp);
    if (!g_ctx) {
        llama_free_model(g_model);
        g_model = nullptr;
        return "bitnet.cpp could not make room for the conversation: try a shorter context.";
    }
    g_path = path;
    return "";
}

std::string info_json() {
    if (!g_model) return "{}";
    char desc[256] = {0};
    llama_model_desc(g_model, desc, sizeof desc);
    char name[256] = {0};
    llama_model_meta_val_str(g_model, "general.name", name, sizeof name);
    std::string base = g_path.substr(g_path.find_last_of('/') + 1);
    return std::string("{\"name\":\"") + esc(name[0] ? name : base) + "\",\"arch\":\"bitnet\",\"desc\":\"bitnet.cpp · " + esc(desc) +
           "\",\"size_bytes\":" + std::to_string(llama_model_size(g_model)) +
           ",\"n_params\":" + std::to_string(llama_model_n_params(g_model)) +
           ",\"n_ctx_train\":" + std::to_string(llama_n_ctx_train(g_model)) +
           ",\"n_ctx\":" + std::to_string(g_n_ctx) + ",\"n_threads\":" + std::to_string(g_threads) +
           ",\"supports_thinking\":false,\"has_template\":true}";
}

std::string chat(const std::vector<Msg> & msgs_in, const Params & p, const PromptFn & on_prompt, const TextFn & on_text) {
    auto fail = [](const std::string & why) {
        return std::string("{\"ok\":false,\"content\":\"\",\"reasoning\":\"\",\"error\":\"") + esc(why) + "\",\"stats\":{\"stop_reason\":\"error\"}}";
    };
    if (!g_ctx) return fail("No model is loaded.");
    g_stop = false;
    const auto t0 = clk::now();

    // leave room to write: the oldest turns go when the chat is longer than the memory holds
    std::vector<Msg> msgs = msgs_in;
    const int room = std::min(std::max(p.max_tokens, 64), g_n_ctx / 2);
    int dropped = 0;
    std::vector<llama_token> toks = tokenize(render(msgs));
    while ((int) toks.size() > g_n_ctx - room) {
        auto first = std::find_if(msgs.begin(), msgs.end(), [](const Msg & m) { return m.role != "system"; });
        if (first == msgs.end() || first + 1 >= msgs.end()) break;  // only the last message is left
        auto next = first + 1;
        msgs.erase(first, (next->role == "assistant" && next + 1 < msgs.end()) ? next + 1 : next);
        dropped++;
        toks = tokenize(render(msgs));
    }
    if ((int) toks.size() > g_n_ctx - 16) return fail("This message is longer than the model's memory: shorten it, or raise the context size.");

    // what the memory already holds of this conversation is not read again
    size_t keep = 0;
    while (keep < g_cache.size() && keep < toks.size() && g_cache[keep] == toks[keep]) keep++;
    if (keep == toks.size()) keep--;  // the last token is read again for the next word's odds
    if (!llama_kv_cache_seq_rm(g_ctx, 0, (llama_pos) keep, -1)) {
        llama_kv_cache_clear(g_ctx);
        keep = 0;
    }
    g_cache.resize(keep);

    const int total = (int) (toks.size() - keep);
    for (size_t i = keep; i < toks.size(); i += 512) {
        if (g_stop) break;
        int n = (int) std::min<size_t>(512, toks.size() - i);
        if (llama_decode(g_ctx, llama_batch_get_one(&toks[i], n, (llama_pos) i, 0)) != 0) {
            llama_kv_cache_clear(g_ctx);
            g_cache.clear();
            return fail("bitnet.cpp could not read the conversation.");
        }
        g_cache.insert(g_cache.end(), toks.begin() + i, toks.begin() + i + n);
        if (on_prompt) on_prompt((int) (i + n - keep), total);
    }
    const double t_prompt = ms_since(t0);

    auto chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (p.repeat > 1.0f) {
        llama_sampler_chain_add(chain, llama_sampler_init_penalties(llama_n_vocab(g_model), llama_token_eos(g_model),
                                                                    llama_token_nl(g_model), 64, p.repeat, 0.0f, 0.0f, false, false));
    }
    if (p.temp <= 0.0f) {
        llama_sampler_chain_add(chain, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(chain, llama_sampler_init_top_k(std::max(1, p.top_k)));
        llama_sampler_chain_add(chain, llama_sampler_init_top_p(p.top_p, 1));
        llama_sampler_chain_add(chain, llama_sampler_init_min_p(p.min_p, 1));
        llama_sampler_chain_add(chain, llama_sampler_init_temp(p.temp));
        uint32_t seed = p.seed >= 0 ? (uint32_t) p.seed : std::random_device{}();
        llama_sampler_chain_add(chain, llama_sampler_init_dist(seed));
    }

    std::string content, pending;
    std::string stop = g_stop ? "stopped" : "eos";
    int n_gen = 0;
    double t_first = 0;
    const auto t1 = clk::now();
    while (!g_stop) {
        if (n_gen >= p.max_tokens) {
            stop = "length";
            break;
        }
        if ((int) g_cache.size() >= g_n_ctx) {
            stop = "length";
            break;
        }
        llama_token t = llama_sampler_sample(chain, g_ctx, -1);
        if (llama_token_is_eog(g_model, t)) break;
        n_gen++;
        if (n_gen == 1) t_first = ms_since(t0);
        pending += piece(t, false);
        size_t whole = whole_utf8(pending);
        if (whole > 0) {
            std::string out = pending.substr(0, whole);
            pending.erase(0, whole);
            content += out;
            if (on_text) on_text(out, n_gen);
        }
        g_cache.push_back(t);
        if (llama_decode(g_ctx, llama_batch_get_one(&t, 1, (llama_pos) (g_cache.size() - 1), 0)) != 0) {
            stop = "error";
            break;
        }
    }
    if (g_stop) stop = "stopped";
    if (!pending.empty()) content += pending;
    llama_sampler_free(chain);
    const double t_gen = ms_since(t1);

    return std::string("{\"ok\":") + (stop == "error" ? "false" : "true") + ",\"content\":\"" + esc(content) +
           "\",\"reasoning\":\"\",\"error\":\"" + (stop == "error" ? "bitnet.cpp stopped while writing." : "") +
           "\",\"stats\":{\"n_prompt\":" + std::to_string(toks.size()) + ",\"n_reused\":" + std::to_string(keep) +
           ",\"n_evaluated\":" + std::to_string(total) + ",\"n_generated\":" + std::to_string(n_gen) +
           ",\"t_prompt_ms\":" + std::to_string(t_prompt) + ",\"t_gen_ms\":" + std::to_string(t_gen) +
           ",\"t_first_ms\":" + std::to_string(t_first > 0 ? t_first : t_prompt) + ",\"n_dropped\":" + std::to_string(dropped) +
           ",\"stop_reason\":\"" + stop + "\"}}";
}

void stop() { g_stop = true; }

void reset() {
    if (g_ctx) llama_kv_cache_clear(g_ctx);
    g_cache.clear();
}

void unload() {
    if (g_ctx) llama_free(g_ctx);
    if (g_model) llama_free_model(g_model);
    g_ctx = nullptr;
    g_model = nullptr;
    g_cache.clear();
    g_path.clear();
}

}  // namespace bitnet_lite
