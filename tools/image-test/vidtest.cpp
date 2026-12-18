// vidtest <diffusion> <t5> <vae|tae> <prompt> <out-prefix> [width height frames steps cfg shift sampler scheduler seed threads]
// Wan video the way the app makes it (app/src/main/cpp/pictures.cpp): frames written as <out-prefix>NNN.ppm.
#include "stable-diffusion.h"
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <sys/resource.h>

static void log_cb(enum sd_log_level_t level, const char * text, void *) {
    if (level >= SD_LOG_WARN) std::fprintf(stderr, "%s", text);
}
static void gen_progress_cb(const sd_generation_progress_t * p, void *) {
    std::printf("  stage %s %lld/%lld\n", p->stage ? p->stage : "?", (long long) p->completed, (long long) p->total);
    std::fflush(stdout);
}

int main(int argc, char ** argv) {
    if (argc < 6) return 2;
    auto arg = [&](int i, const char * d) { return argc > i && argv[i][0] ? argv[i] : d; };
    sd_set_log_callback(log_cb, nullptr);
    sd_ctx_params_t cp;
    sd_ctx_params_init(&cp);
    cp.diffusion_model_path = argv[1];
    cp.t5xxl_path = argv[2];
    if (std::strstr(argv[3], "tae")) cp.taesd_path = argv[3]; else cp.vae_path = argv[3];
    cp.n_threads = std::atoi(arg(15, "4"));
    cp.enable_mmap = true;
    cp.diffusion_flash_attn = true;
    auto t0 = std::chrono::steady_clock::now();
    sd_ctx_t * ctx = new_sd_ctx(&cp);
    if (!ctx) { std::fprintf(stderr, "load failed\n"); return 1; }
    std::printf("loaded in %.1fs (%s), video: %d\n",
                std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count(),
                sd_get_model_version_name(ctx), (int) sd_ctx_supports_video_generation(ctx));
    sd_vid_gen_params_t vp;
    sd_vid_gen_params_init(&vp);
    vp.prompt = argv[4];
    vp.negative_prompt = std::getenv("NEG") ? std::getenv("NEG") : "";
    vp.width = std::atoi(arg(6, "480"));
    vp.height = std::atoi(arg(7, "272"));
    vp.video_frames = std::atoi(arg(8, "17"));
    vp.sample_params.sample_steps = std::atoi(arg(9, "4"));
    vp.sample_params.guidance.txt_cfg = (float) std::atof(arg(10, "1"));
    vp.sample_params.flow_shift = (float) std::atof(arg(11, "3"));
    const sample_method_t m = str_to_sample_method(arg(12, "euler"));
    if (m != SAMPLE_METHOD_COUNT) vp.sample_params.sample_method = m;
    if (argc > 13 && argv[13][0]) vp.sample_params.scheduler = str_to_scheduler(argv[13]);
    vp.seed = std::atol(arg(14, "42"));
    if (const char * t = std::getenv("VIDTEST_TILE")) {  // as the app decodes: in tiles of this many pixels
        vp.vae_tiling_params.enabled = true;
        vp.vae_tiling_params.tile_size_w = vp.vae_tiling_params.tile_size_h = std::atoi(t);
        vp.vae_tiling_params.target_overlap = 0.2f;
    }
    sd_set_generation_progress_callback(ctx, gen_progress_cb, nullptr);
    t0 = std::chrono::steady_clock::now();
    sd_video_generation_result_t * res = nullptr;
    const bool ok = generate_video(ctx, &vp, &res);
    const double t_gen = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    if (!ok || !res || res->frame_count < 1) { std::fprintf(stderr, "generate failed\n"); return 1; }
    struct rusage ru;
    getrusage(RUSAGE_SELF, &ru);
    std::printf("generated %d frames %ux%u at %d fps in %.1fs, peak memory %.2f GB\n", res->frame_count,
                res->frames[0].width, res->frames[0].height, res->fps, t_gen, ru.ru_maxrss / 1048576.0);
    for (int k = 0; k < res->frame_count; k++) {
        const sd_image_t & im = res->frames[k];
        char path[1024];
        std::snprintf(path, sizeof path, "%s%03d.ppm", argv[5], k);
        FILE * f = std::fopen(path, "wb");
        std::fprintf(f, "P6\n%u %u\n255\n", im.width, im.height);
        for (uint32_t i = 0; i < im.width * im.height; i++) std::fwrite(im.data + i * im.channel, 1, 3, f);
        std::fclose(f);
    }
    free_sd_video_generation_result(res);
    free_sd_ctx(ctx);
    return 0;
}
