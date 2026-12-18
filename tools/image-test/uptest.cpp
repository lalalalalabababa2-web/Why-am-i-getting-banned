// uptest <esrgan.pth> <in.ppm> <out.ppm> [threads]
// Makes a picture bigger the way the app does (pictures.cpp nativeUpscale: 128 px tiles, the
// model's own factor) and prints the time, for the "images" CI run.
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <vector>
#include "stable-diffusion.h"

int main(int argc, char ** argv) {
    if (argc < 4) { std::fprintf(stderr, "usage: uptest model in.ppm out.ppm [threads]\n"); return 2; }
    const int threads = argc > 4 ? std::atoi(argv[4]) : 4;
    FILE * f = std::fopen(argv[2], "rb");
    if (!f) { std::fprintf(stderr, "cannot open %s\n", argv[2]); return 1; }
    unsigned w = 0, h = 0, maxv = 0;
    if (std::fscanf(f, "P6 %u %u %u", &w, &h, &maxv) != 3 || maxv != 255) { std::fprintf(stderr, "not a P6 ppm\n"); return 1; }
    std::fgetc(f);
    std::vector<uint8_t> px((size_t) w * h * 3);
    if (std::fread(px.data(), 1, px.size(), f) != px.size()) { std::fprintf(stderr, "short ppm\n"); return 1; }
    std::fclose(f);
    std::printf("model scale (metadata): %d\n", get_upscaler_model_scale(argv[1]));
    auto t0 = std::chrono::steady_clock::now();
    upscaler_ctx_t * up = new_upscaler_ctx(argv[1], false, threads, 128, nullptr, nullptr);
    if (!up) { std::fprintf(stderr, "upscaler failed to load\n"); return 1; }
    const double t_load = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    const int factor = get_upscale_factor(up);
    std::printf("loaded in %.1fs, factor %d\n", t_load, factor);
    sd_image_t in{w, h, 3, px.data()};
    sd_image_generation_result_t * res = nullptr;
    t0 = std::chrono::steady_clock::now();
    const bool ok = upscale(up, in, (uint32_t) (factor > 0 ? factor : 1), &res);
    const double t_up = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    if (!ok || !res || res->count < 1 || !res->items[0].image.data) { std::fprintf(stderr, "upscale failed\n"); return 1; }
    const sd_image_t & im = res->items[0].image;
    std::printf("upscaled %ux%u -> %ux%u (%u channels) in %.1fs\n", w, h, im.width, im.height, im.channel, t_up);
    FILE * o = std::fopen(argv[3], "wb");
    std::fprintf(o, "P6\n%u %u\n255\n", im.width, im.height);
    for (uint32_t i = 0; i < im.width * im.height; i++) std::fwrite(im.data + i * im.channel, 1, 3, o);
    std::fclose(o);
    double mean = 0;
    const size_t n = (size_t) im.width * im.height * im.channel;
    for (size_t i = 0; i < n; i++) mean += im.data[i];
    std::printf("pixels: mean %.1f\n", mean / n);
    free_sd_image_generation_result(res);
    free_upscaler_ctx(up);
    return 0;
}
