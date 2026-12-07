// MNN engine on a real MNN model: the app's own engine code (mnn_engine.cpp), asked a question
// with one right answer, then a follow-up that reuses what the model already read, then a stop.
// Usage: test_mnn <model folder>/config.json [threads]
#include "mnn_engine.h"

#include <thread>

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <chrono>
#include <string>

static int failures = 0;

static void check(bool ok, const char * what) {
    printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) failures++;
}

static std::string field(const std::string & json, const std::string & key) {
    auto k = json.find("\"" + key + "\":");
    if (k == std::string::npos) return "";
    k += key.size() + 3;
    if (json[k] == '"') {
        std::string out;
        for (size_t i = k + 1; i < json.size() && json[i] != '"'; i++) {
            if (json[i] == '\\' && i + 1 < json.size()) {
                i++;
                out += json[i] == 'n' ? '\n' : json[i] == 't' ? '\t' : json[i];
                continue;
            }
            out += json[i];
        }
        return out;
    }
    auto e = json.find_first_of(",}", k);
    return json.substr(k, e - k);
}

static std::string lower(std::string s) {
    std::transform(s.begin(), s.end(), s.begin(), [](unsigned char c) { return (char) std::tolower(c); });
    return s;
}

int main(int argc, char ** argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: %s model/config.json [threads]\n", argv[0]);
        return 2;
    }
    int threads = argc > 2 ? atoi(argv[2]) : 4;
    std::string err = mnn_lite::load(argv[1], 2048, threads, false, "/tmp");
    check(err.empty(), ("load " + std::string(argv[1]) + (err.empty() ? "" : ": " + err)).c_str());
    if (!err.empty()) return 1;

    mnn_lite::Params p;
    p.temp = 0.0f;  // the most likely words: the same answer every run
    p.max_tokens = 48;
    std::vector<mnn_lite::Msg> msgs = {
        {"system", "You are a helpful assistant. Answer briefly."},
        {"user", "What is the capital of France?"},
    };
    std::string streamed;
    std::string out = mnn_lite::chat(msgs, p, nullptr, [&](const std::string & t, int) { streamed += t; });
    std::string content = field(out, "content");
    printf("reply: %s\nstats: %s\n", content.c_str(), out.substr(out.find("\"stats\"")).c_str());
    check(field(out, "ok") == "true", "reply written");
    check(lower(content).find("paris") != std::string::npos, "knows the capital of France");
    check(streamed == content, "streamed text matches the reply");
    double gen_ms = atof(field(out, "t_gen_ms").c_str());
    int n_gen = atoi(field(out, "n_generated").c_str());
    if (gen_ms > 0) printf("writing: %.1f tokens/s (%d tokens)\n", n_gen * 1000.0 / gen_ms, n_gen);

    // a follow-up: what the model read last time stays in its memory
    msgs.push_back({"assistant", content});
    msgs.push_back({"user", "And of Germany?"});
    out = mnn_lite::chat(msgs, p, nullptr, nullptr);
    content = field(out, "content");
    printf("reply 2: %s\nstats: %s\n", content.c_str(), out.substr(out.find("\"stats\"")).c_str());
    check(lower(content).find("berlin") != std::string::npos, "follow-up: knows the capital of Germany");
    check(atoi(field(out, "n_reused").c_str()) > 10, "follow-up reuses the conversation already read");

    // a stop while it writes: it ends early and says so, and the next reply still works
    p.max_tokens = 400;
    msgs.push_back({"assistant", content});
    msgs.push_back({"user", "Write a long story about a lighthouse keeper."});
    std::thread stopper([] { std::this_thread::sleep_for(std::chrono::milliseconds(1500)); mnn_lite::stop(); });
    out = mnn_lite::chat(msgs, p, nullptr, nullptr);
    stopper.join();
    check(field(out, "stop_reason") == "stopped", ("stop ends the reply (" + field(out, "stop_reason") + ", " + field(out, "n_generated") + " tokens)").c_str());
    msgs.resize(2);
    p.max_tokens = 48;
    out = mnn_lite::chat(msgs, p, nullptr, nullptr);
    check(lower(field(out, "content")).find("paris") != std::string::npos, "answers again after a stop");

    mnn_lite::unload();
    printf("\n%s (%d failures)\n", failures ? "FAILED" : "ALL PASSED", failures);
    return failures ? 1 : 0;
}
