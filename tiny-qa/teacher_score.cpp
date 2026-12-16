// teacher_score: a teacher model's log-probs at every answer token of given token sequences, for logit distillation
// (bit_distill_kaggle.py). The teacher reads each sequence once, all of it in one batch, and for every answer token
// writes the log-prob it gave that token plus its K most likely tokens there, so the student can be trained towards
// the teacher's whole next-token distribution rather than one sampled token.
//
// Build: copied into llama.cpp's tools/ as its own target by bit_distill_kaggle.py (any llama.cpp with
// common_init_from_params returning a pointer, Nov 2026 on). Run with the usual llama.cpp model flags:
//
//     TS_IN=seqs.bin TS_OUT=scores.bin TS_K=16 llama-teacher-score -m teacher.gguf -c 4096 -b 4096 -ub 512 -ngl 99
//
// TS_IN:  int32 n, then per sequence: int32 len, int32 start, int32 ids[len]; the answer is ids[start:], start >= 1
// TS_OUT: int32 n, int32 K, then per sequence and answer token j (start <= j < len), all predicted from ids[:j]:
//         float lp(ids[j]), int32 top_id[K], float top_lp[K] (top_lp falling). A stopped run carries on from a
//         partial TS_OUT: its complete sequences are kept, the rest is redone.

#include "arg.h"
#include "common.h"
#include "llama.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <thread>
#include <unistd.h>
#include <vector>

struct seq_t { int32_t start; std::vector<int32_t> ids; };

static size_t rec_bytes(const seq_t & s, int K) {
    return size_t(s.ids.size() - s.start) * (sizeof(float) + K * (sizeof(int32_t) + sizeof(float)));
}

int main(int argc, char ** argv) {
    const char * in_path  = getenv("TS_IN");
    const char * out_path = getenv("TS_OUT");
    const int K = getenv("TS_K") ? atoi(getenv("TS_K")) : 16;
    if (!in_path || !out_path || K < 1 || K > 256) {
        fprintf(stderr, "set TS_IN, TS_OUT (and TS_K, 1..256)\n");
        return 1;
    }

    // ---- the sequences
    std::vector<seq_t> seqs;
    int32_t max_len = 0;
    {
        FILE * f = fopen(in_path, "rb");
        if (!f) { fprintf(stderr, "can't open %s\n", in_path); return 1; }
        int32_t n = 0;
        if (fread(&n, 4, 1, f) != 1) { fprintf(stderr, "bad %s\n", in_path); return 1; }
        seqs.resize(n);
        for (auto & s : seqs) {
            int32_t len = 0;
            if (fread(&len, 4, 1, f) != 1 || fread(&s.start, 4, 1, f) != 1 || len < 2 || s.start < 1 || s.start >= len) {
                fprintf(stderr, "bad sequence in %s\n", in_path); return 1;
            }
            s.ids.resize(len);
            if (fread(s.ids.data(), 4, len, f) != size_t(len)) { fprintf(stderr, "short %s\n", in_path); return 1; }
            max_len = std::max(max_len, len);
        }
        fclose(f);
    }

    // ---- carry on from a partial output
    size_t done = 0;
    FILE * out = nullptr;
    {
        FILE * f = fopen(out_path, "rb");
        if (f) {
            int32_t hn = 0, hk = 0;
            fseek(f, 0, SEEK_END);
            long size = ftell(f);
            fseek(f, 0, SEEK_SET);
            bool ok = fread(&hn, 4, 1, f) == 1 && fread(&hk, 4, 1, f) == 1 && hn == int32_t(seqs.size()) && hk == K;
            fclose(f);
            if (ok) {
                size_t pos = 8;
                while (done < seqs.size() && pos + rec_bytes(seqs[done], K) <= size_t(size)) {
                    pos += rec_bytes(seqs[done], K);
                    done++;
                }
                if (truncate(out_path, pos) != 0) { fprintf(stderr, "can't truncate %s\n", out_path); return 1; }
                out = fopen(out_path, "ab");
            }
        }
        if (!out) {
            done = 0;
            out = fopen(out_path, "wb");
            int32_t hn = int32_t(seqs.size());
            fwrite(&hn, 4, 1, out);
            fwrite(&K, 4, 1, out);
        }
    }
    fprintf(stderr, "teacher_score: %zu sequences (longest %d tokens), %zu already done, top %d\n",
            seqs.size(), max_len, done, K);
    if (done == seqs.size()) { fclose(out); fprintf(stderr, "teacher_score: all done\n"); return 0; }

    // ---- the teacher
    common_params params;
    common_init();
    if (!common_params_parse(argc, argv, params, LLAMA_EXAMPLE_COMMON)) {
        return 1;
    }
    params.n_parallel = 1;
    params.n_ctx   = std::max<int32_t>(params.n_ctx, max_len);
    params.n_batch = std::max<int32_t>(params.n_batch, max_len);     // a whole sequence in one llama_decode
    llama_backend_init();
    llama_numa_init(params.numa);
    auto init = common_init_from_params(params);
    llama_model * model = init->model();
    llama_context * ctx = init->context();
    if (!model || !ctx) { fprintf(stderr, "can't load the model\n"); return 1; }
    const int n_vocab = llama_vocab_n_tokens(llama_model_get_vocab(model));
    const int n_threads = std::max(1, int(std::thread::hardware_concurrency()));

    llama_batch batch = llama_batch_init(max_len, 0, 1);
    std::vector<float> rec;
    const auto t0 = std::chrono::steady_clock::now();
    size_t n_tok = 0;

    for (size_t si = done; si < seqs.size(); si++) {
        const seq_t & s = seqs[si];
        const int len = int(s.ids.size()), n_ans = len - s.start;
        llama_memory_clear(llama_get_memory(ctx), true);
        batch.n_tokens = len;
        for (int i = 0; i < len; i++) {
            batch.token[i] = s.ids[i];
            batch.pos[i] = i;
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = i >= s.start - 1 && i < len - 1;       // position i predicts token i + 1
        }
        if (llama_decode(ctx, batch) != 0) { fprintf(stderr, "decode failed at sequence %zu\n", si); return 1; }

        // one record: per answer token, lp + K ids + K lps, as floats (the ids written as int32 bit patterns)
        const int stride = 1 + 2 * K;
        rec.assign(size_t(n_ans) * stride, 0.0f);
        std::atomic<int> next{0};
        auto work = [&]() {
            std::vector<int32_t> idx(n_vocab);
            for (int j; (j = next.fetch_add(1)) < n_ans;) {
                const float * l = llama_get_logits_ith(ctx, s.start - 1 + j);
                float mx = l[0];
                for (int v = 1; v < n_vocab; v++) mx = std::max(mx, l[v]);
                double sum = 0.0;
                for (int v = 0; v < n_vocab; v++) sum += std::exp(double(l[v] - mx));
                const float lse = mx + float(std::log(sum));
                for (int v = 0; v < n_vocab; v++) idx[v] = v;
                std::partial_sort(idx.begin(), idx.begin() + K, idx.end(),
                                  [l](int32_t a, int32_t b) { return l[a] > l[b]; });
                float * r = rec.data() + size_t(j) * stride;
                r[0] = l[s.ids[s.start + j]] - lse;
                for (int k = 0; k < K; k++) {
                    std::memcpy(&r[1 + k], &idx[k], 4);
                    r[1 + K + k] = l[idx[k]] - lse;
                }
            }
        };
        std::vector<std::thread> pool;
        for (int t = 0; t < std::min(n_threads, n_ans); t++) pool.emplace_back(work);
        for (auto & t : pool) t.join();

        // the file layout is lp, ids[K], lps[K] per token: exactly rec's
        fwrite(rec.data(), sizeof(float), rec.size(), out);
        fflush(out);
        n_tok += len;
        if ((si + 1) % 50 == 0 || si + 1 == seqs.size()) {
            const double dt = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
            fprintf(stderr, "teacher_score: %zu/%zu sequences, %.0f tokens/s, %.1f min left\n", si + 1, seqs.size(),
                    n_tok / dt, dt / (si + 1 - done) * (seqs.size() - si - 1) / 60.0);
        }
    }
    llama_batch_free(batch);
    fclose(out);
    fprintf(stderr, "teacher_score: all done\n");
    return 0;
}
