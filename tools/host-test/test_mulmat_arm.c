// ggml's matrix multiply with Q1_0 / Q2_0 weights (Bonsai), as patched by third_party/patches/0001-q1q2-neon.patch,
// against a plain reference: weights dequantized, activations rounded through Q8_0 the way the CPU backend does.
// The shapes and thread counts hit the 1-, 2- and 4-row kernels, the four-rows-one-column path and the long-run
// chunking. Run it after moving llama.cpp to a new version (the patch edits ggml's mul_mat loop). Without an ARM
// computer, cross-compile and run it emulated, once with int8 matmul (4x4 kernels) and once without (2x2):
//
//   apt-get install qemu-user-static gcc-aarch64-linux-gnu g++-aarch64-linux-gnu
//   sh third_party/patches/apply.sh
//   cmake -S third_party/llama.cpp -B /tmp/mm-arm -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_SYSTEM_NAME=Linux \
//     -DCMAKE_SYSTEM_PROCESSOR=aarch64 -DCMAKE_C_COMPILER=aarch64-linux-gnu-gcc -DCMAKE_CXX_COMPILER=aarch64-linux-gnu-g++ \
//     -DBUILD_SHARED_LIBS=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_TOOLS=OFF \
//     -DLLAMA_BUILD_SERVER=OFF -DLLAMA_BUILD_APP=OFF -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_COMMON=OFF -DGGML_NATIVE=OFF \
//     -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+i8mm -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF -DGGML_CPU_KLEIDIAI=OFF \
//     -DGGML_CPU_REPACK=OFF && cmake --build /tmp/mm-arm --target ggml
//   aarch64-linux-gnu-gcc -O1 -static -I third_party/llama.cpp/ggml/include tools/host-test/test_mulmat_arm.c \
//     /tmp/mm-arm/ggml/src/libggml{,-cpu,-base}.a -lstdc++ -lm -lpthread -o mm
//   qemu-aarch64-static -cpu max ./mm        (again with GGML_CPU_ARM_ARCH=armv8-a and -cpu cortex-a53)
#include "ggml.h"
#include "ggml-cpu.h"
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static float frand(void) { return (float) rand() / RAND_MAX * 2.0f - 1.0f; }

static int check(enum ggml_type type, int K, int M, int N, int nth) {
    struct ggml_init_params ip = { 256u << 20, NULL, false };
    struct ggml_context * ctx = ggml_init(ip);
    struct ggml_tensor * w = ggml_new_tensor_2d(ctx, type, K, M);
    struct ggml_tensor * x = ggml_new_tensor_2d(ctx, GGML_TYPE_F32, K, N);
    float * wf = malloc(sizeof(float) * K * M);
    for (int i = 0; i < K * M; i++) wf[i] = frand();
    ggml_quantize_chunk(type, wf, w->data, 0, M, K, NULL);
    ggml_get_type_traits(type)->to_float(w->data, wf, (int64_t) K * M);  // what the kernels see
    float * xf = (float *) x->data;
    for (int i = 0; i < K * N; i++) xf[i] = frand();
    float * xq = malloc(sizeof(float) * K * N);
    void * q8 = malloc(ggml_row_size(GGML_TYPE_Q8_0, K) * N);
    ggml_quantize_chunk(GGML_TYPE_Q8_0, xf, q8, 0, N, K, NULL);
    ggml_get_type_traits(GGML_TYPE_Q8_0)->to_float(q8, xq, (int64_t) K * N);

    struct ggml_tensor * y = ggml_mul_mat(ctx, w, x);
    struct ggml_cgraph * gf = ggml_new_graph(ctx);
    ggml_build_forward_expand(gf, y);
    ggml_graph_compute_with_ctx(ctx, gf, nth);

    double maxerr = 0, scale = 0;
    for (int n = 0; n < N; n++)
        for (int m = 0; m < M; m++) {
            double ref = 0;
            for (int k = 0; k < K; k++) ref += (double) wf[m * K + k] * xq[n * K + k];
            double got = ((float *) y->data)[n * M + m];
            maxerr = fmax(maxerr, fabs(got - ref));
            scale = fmax(scale, fabs(ref));
        }
    int ok = maxerr <= 1e-3 * scale + 1e-3;
    if (!ok) printf("FAIL %s K=%d M=%d N=%d threads=%d: max error %.4g (scale %.4g)\n", ggml_type_name(type), K, M, N, nth, maxerr, scale);
    free(wf); free(xq); free(q8);
    ggml_free(ctx);
    return ok;
}

int main(void) {
    srand(1);
    const enum ggml_type types[] = { GGML_TYPE_Q1_0, GGML_TYPE_Q2_0 };
    const int Ks[] = { 256, 640 };
    const int Ms[] = { 4, 6, 64, 68, 100, 1024 };
    const int Ns[] = { 1, 2, 3, 4, 5, 6, 8, 12, 16, 17, 33 };
    const int ths[] = { 1, 3, 4 };
    int all = 0, bad = 0;
    for (int t = 0; t < 2; t++) for (int a = 0; a < 2; a++) for (int b = 0; b < 6; b++)
        for (int c = 0; c < 11; c++) for (int d = 0; d < 3; d++) {
            all++;
            bad += !check(types[t], Ks[a], Ms[b], Ns[c], ths[d]);
        }
    printf("%d of %d cases right\n", all - bad, all);
    return bad != 0;
}
