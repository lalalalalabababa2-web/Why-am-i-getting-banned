// sdtest <model> <prompt> <out.ppm> [width height steps cfg seed threads sampler taesd scheduler llm vae]
// With an llm (text encoder) given, <model> is the diffusion model of a model in parts (FLUX.2 klein, Z-Image).
#include <algorithm>
#include "stable-diffusion.h"
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

static void log_cb(enum sd_log_level_t level, const char * text, void *) {
    if (level >= SD_LOG_WARN || (level == SD_LOG_INFO && std::strstr(text, "repacked"))) std::fprintf(stderr, "%s", text);
}
static void progress_cb(int step, int steps, float t, void *) {
    std::fprintf(stderr, "  step %d/%d %.2fs\n", step, steps, t);
}
// the same callbacks the app uses (app/src/main/cpp/pictures.cpp): stages and step previews
static int n_previews = 0;
static void gen_progress_cb(const sd_generation_progress_t * p, void *) {
    std::printf("  stage %s %lld/%lld\n", p->stage ? p->stage : "?", (long long) p->completed, (long long) p->total);
}
static void preview_cb(int step, int frame_count, sd_image_t * frames, bool, void *) {
    n_previews++;
    if (frame_count > 0 && frames) std::printf("  preview step %d: %ux%u x%u\n", step, frames[0].width, frames[0].height, frames[0].channel);
}

int main(int argc, char ** argv) {
    if (argc < 4) return 2;
    const int w = argc > 4 ? std::atoi(argv[4]) : 512, h = argc > 5 ? std::atoi(argv[5]) : 512;
    const int steps = argc > 6 ? std::atoi(argv[6]) : 1;
    const float cfg = argc > 7 ? (float) std::atof(argv[7]) : 1.0f;
    const long seed = argc > 8 ? std::atol(argv[8]) : 42;
    const int threads = argc > 9 ? std::atoi(argv[9]) : 4;
    sd_set_log_callback(log_cb, nullptr);
    sd_set_progress_callback(progress_cb, nullptr);
    sd_ctx_params_t cp;
    sd_ctx_params_init(&cp);
    const bool parts = argc > 13 && argv[13][0];
    if (parts) {
        cp.diffusion_model_path = argv[1];
        cp.llm_path = argv[13];
        if (argc > 14 && argv[14][0]) cp.vae_path = argv[14];
    } else {
        cp.model_path = argv[1];
    }
    cp.n_threads = threads;
    cp.enable_mmap = true;
    cp.diffusion_flash_attn = true;  // as the app loads it
    if (argc > 11 && argv[11][0]) cp.taesd_path = argv[11];
    auto t0 = std::chrono::steady_clock::now();
    sd_ctx_t * ctx = new_sd_ctx(&cp);
    if (!ctx) { std::fprintf(stderr, "load failed\n"); return 1; }
    const double t_load = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    std::printf("loaded %s in %.1fs (%s)\n", argv[1], t_load, sd_get_model_version_name(ctx));
    sd_img_gen_params_t gp;
    sd_img_gen_params_init(&gp);
    gp.prompt = argv[2];
    gp.negative_prompt = "";
    gp.width = w;
    gp.height = h;
    gp.seed = seed;
    gp.batch_count = 1;
    gp.sample_params.sample_steps = steps;
    gp.sample_params.guidance.txt_cfg = cfg;
    if (argc > 10 && argv[10][0]) gp.sample_params.sample_method = str_to_sample_method(argv[10]);
    if (argc > 12 && argv[12][0]) gp.sample_params.scheduler = str_to_scheduler(argv[12]);
    if (std::getenv("SDTEST_TILED")) {  // as the app does when memory is short
        gp.vae_tiling_params.enabled = true;
        gp.vae_tiling_params.tile_size_w = gp.vae_tiling_params.tile_size_h = 320;
        gp.vae_tiling_params.target_overlap = 0.2f;
    }
    if (std::getenv("SDTEST_SKIP") && steps >= 10) {  // as the app's "Skip similar steps"
        sd_cache_params_init(&gp.cache);
        gp.cache.mode = SD_CACHE_SPECTRUM;
        gp.cache.spectrum_warmup_steps = std::max(3, steps / 5);
    }
    sd_set_generation_progress_callback(ctx, gen_progress_cb, nullptr);
    sd_set_preview_callback(preview_cb, PREVIEW_PROJ, 1, true, false, nullptr);
    t0 = std::chrono::steady_clock::now();
    sd_image_generation_result_t * res = nullptr;
    const bool ok = generate_image(ctx, &gp, &res);
    const double t_gen = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    if (!ok || !res || res->count < 1) { std::fprintf(stderr, "generate failed\n"); return 1; }
    const sd_image_t & im = res->items[0].image;
    std::printf("generated %ux%u (%u channels) in %.1fs\n", im.width, im.height, im.channel, t_gen);
    FILE * f = std::fopen(argv[3], "wb");
    std::fprintf(f, "P6\n%u %u\n255\n", im.width, im.height);
    for (uint32_t i = 0; i < im.width * im.height; i++) std::fwrite(im.data + i * im.channel, 1, 3, f);
    std::fclose(f);
    double mean = 0, var = 0;
    const size_t n = (size_t) im.width * im.height * im.channel;
    for (size_t i = 0; i < n; i++) mean += im.data[i];
    mean /= n;
    for (size_t i = 0; i < n; i++) var += (im.data[i] - mean) * (im.data[i] - mean);
    std::printf("pixels: mean %.1f, std %.1f\n", mean, std::sqrt(var / n));
    std::printf("previews: %d\n", n_previews);
    free_sd_image_generation_result(res);
    free_sd_ctx(ctx);
    return 0;
}
