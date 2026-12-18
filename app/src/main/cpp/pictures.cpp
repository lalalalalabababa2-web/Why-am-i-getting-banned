// Making pictures: stable-diffusion.cpp on the same ggml as the chat engine. One picture model at
// a time; load, make and unload come from one thread at a time (PictureEngine.kt keeps them on
// its own thread), cancel from anywhere.
#include "engine.h"
#include "stable-diffusion.h"

#include <android/log.h>
#include <jni.h>
#include <nlohmann/json.hpp>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <mutex>
#include <string>
#include <vector>

using json = nlohmann::json;

#define TAG "OfflineAI.pictures"

namespace {

sd_ctx_t *          g_ctx = nullptr;
std::string         g_key;
std::string         g_error;
std::atomic<bool>   g_busy{false};
// How far making a picture bigger has got, in tiles (sd.cpp reports each through its plain progress callback).
std::atomic<int>    g_up_done{0};
std::atomic<int>    g_up_total{0};

void upscale_progress(int step, int steps, float, void *) {
    g_up_done.store(step);
    g_up_total.store(steps);
}
std::mutex          g_mu;

// While a picture is being made: who hears about its progress (only from the thread making it).
struct Listener {
    JNIEnv *  env = nullptr;
    jobject   obj = nullptr;
    jmethodID progress = nullptr;
    jmethodID preview = nullptr;
};
thread_local Listener * t_listener = nullptr;

std::string from_bytes(JNIEnv * env, jbyteArray arr) {
    if (!arr) return {};
    const jsize n = env->GetArrayLength(arr);
    std::string s((size_t) n, '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&s[0]));
    return s;
}

jbyteArray to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray arr = env->NewByteArray((jsize) s.size());
    if (arr && !s.empty()) env->SetByteArrayRegion(arr, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return arr;
}

void log_cb(enum sd_log_level_t level, const char * text, void *) {
    int prio = ANDROID_LOG_DEBUG;
    switch (level) {
        case SD_LOG_ERROR: prio = ANDROID_LOG_ERROR; break;
        case SD_LOG_WARN:  prio = ANDROID_LOG_WARN;  break;
        case SD_LOG_INFO:  prio = ANDROID_LOG_INFO;  break;
        default: return;
    }
    __android_log_write(prio, TAG, text);
    if (level == SD_LOG_ERROR && text) {
        g_error = text;
        // the library ends its messages with " --- file.cpp:123": not for people
        const size_t at = g_error.find(" --- ");
        if (at != std::string::npos) g_error.resize(at);
        while (!g_error.empty() && (g_error.back() == '\n' || g_error.back() == ' ')) g_error.pop_back();
    }
}

void progress_cb(const sd_generation_progress_t * p, void *) {
    Listener * l = t_listener;
    if (!l || !p) return;
    jstring stage = l->env->NewStringUTF(p->stage ? p->stage : "");
    l->env->CallVoidMethod(l->obj, l->progress, stage, (jlong) p->completed, (jlong) p->total);
    l->env->DeleteLocalRef(stage);
    if (l->env->ExceptionCheck()) l->env->ExceptionClear();
}

// Each step's picture so far, as the model sees it (a cheap projection of the latent, small and
// soft), so the picture can be watched coming together.
void preview_cb(int, int frame_count, sd_image_t * frames, bool, void *) {
    Listener * l = t_listener;
    if (!l || frame_count < 1 || !frames || !frames[0].data) return;
    const sd_image_t & im = frames[0];
    const int n = (int) (im.width * im.height);
    jintArray px = l->env->NewIntArray(n);
    if (!px) return;
    std::vector<jint> buf((size_t) n);
    for (int i = 0; i < n; i++) {
        const uint8_t * s = im.data + (size_t) i * im.channel;
        const int r = s[0], g = im.channel > 1 ? s[1] : s[0], b = im.channel > 2 ? s[2] : s[0];
        buf[(size_t) i] = (jint) (0xFF000000u | (uint32_t) (r << 16) | (uint32_t) (g << 8) | (uint32_t) b);
    }
    l->env->SetIntArrayRegion(px, 0, n, buf.data());
    l->env->CallVoidMethod(l->obj, l->preview, (jint) im.width, (jint) im.height, px);
    l->env->DeleteLocalRef(px);
    if (l->env->ExceptionCheck()) l->env->ExceptionClear();
}

// A picture handed over as a file of raw RGB bytes (width x height x 3), as PictureJobs writes it.
struct Raw {
    std::vector<uint8_t> px;
    sd_image_t           im{};
};

bool read_raw(const json & j, Raw & out) {
    if (!j.is_object()) return false;
    const std::string path = j.value("path", std::string());
    const int w = j.value("width", 0), h = j.value("height", 0);
    if (path.empty() || w <= 0 || h <= 0 || w > 4096 || h > 4096) return false;
    FILE * f = fopen(path.c_str(), "rb");
    if (!f) return false;
    out.px.resize((size_t) w * h * 3);
    const size_t got = fread(out.px.data(), 1, out.px.size(), f);
    fclose(f);
    if (got != out.px.size()) return false;
    out.im.width = (uint32_t) w;
    out.im.height = (uint32_t) h;
    out.im.channel = 3;
    out.im.data = out.px.data();
    return true;
}

void unload_locked() {
    if (g_ctx) free_sd_ctx(g_ctx);
    g_ctx = nullptr;
    g_key.clear();
}

}  // namespace

extern "C" {

// Loads a picture model (the chat engine's backends must be loaded first: NativeEngine.init).
// [jspec] is JSON: "model" (one file with everything in it, Stable Diffusion 1/2/XL), or
// "diffusion" with its "llm" text encoder and "vae" (FLUX.2 klein, Z-Image), or with its "t5xxl"
// text encoder (Wan video); "taesd" optional.
// Returns null, or why it could not be loaded.
JNIEXPORT jbyteArray JNICALL
Java_app_offlineai_chat_engine_PictureEngine_nativeLoad(JNIEnv * env, jclass, jbyteArray jspec, jint threads) {
    std::lock_guard<std::mutex> lock(g_mu);
    json spec;
    try {
        spec = json::parse(from_bytes(env, jspec));
    } catch (...) {
        return to_bytes(env, std::string("Bad picture model description."));
    }
    const std::string path = spec.value("model", std::string());
    const std::string diffusion = spec.value("diffusion", std::string());
    const std::string llm = spec.value("llm", std::string());
    const std::string vae = spec.value("vae", std::string());
    const std::string taesd = spec.value("taesd", std::string());
    const std::string t5 = spec.value("t5xxl", std::string());
    // "wtype": weights converted as they load ("q8_0", "q4_0", ...), for a big full-precision
    // file brought by the user; "" keeps them as they are in the file
    const std::string wtype = spec.value("wtype", std::string());
    const std::string key = path + "|" + diffusion + "|" + llm + "|" + vae + "|" + taesd + "|" + t5 + "|" + wtype + "|" + std::to_string(threads);
    if (g_ctx && g_key == key) return nullptr;
    unload_locked();
    sd_set_log_callback(log_cb, nullptr);
    g_error.clear();
    sd_ctx_params_t cp;
    sd_ctx_params_init(&cp);
    if (!path.empty()) cp.model_path = path.c_str();
    if (!diffusion.empty()) cp.diffusion_model_path = diffusion.c_str();
    if (!llm.empty()) cp.llm_path = llm.c_str();
    if (!vae.empty()) cp.vae_path = vae.c_str();
    if (!taesd.empty()) cp.taesd_path = taesd.c_str();
    if (!t5.empty()) cp.t5xxl_path = t5.c_str();
    cp.n_threads = threads > 0 ? threads : 4;
    cp.enable_mmap = true;   // the weights stay in the file: less memory, and loading is instant
    cp.diffusion_flash_attn = true;
    if (!wtype.empty()) {
        const sd_type_t t = str_to_sd_type(wtype.c_str());
        if (t != SD_TYPE_COUNT) cp.wtype = t;
    }
    g_ctx = new_sd_ctx(&cp);
    if (!g_ctx) {
        return to_bytes(env, g_error.empty() ? std::string("The picture model could not be loaded.") : g_error);
    }
    g_key = key;
    return nullptr;
}

JNIEXPORT void JNICALL
Java_app_offlineai_chat_engine_PictureEngine_nativeUnload(JNIEnv *, jclass) {
    std::lock_guard<std::mutex> lock(g_mu);
    unload_locked();
}

JNIEXPORT void JNICALL
Java_app_offlineai_chat_engine_PictureEngine_nativeCancel(JNIEnv *, jclass) {
    // no lock: the picture being made holds it
    if (g_busy.load() && g_ctx) sd_cancel_generation(g_ctx, SD_CANCEL_ALL);
}

JNIEXPORT jbyteArray JNICALL
Java_app_offlineai_chat_engine_PictureEngine_nativeLastError(JNIEnv * env, jclass) {
    return to_bytes(env, g_error);
}

// Makes one picture. [request] is JSON: prompt, negative, width, height, steps, cfg, seed, sampler,
// and optionally scheduler, tiled, clip_skip, init + strength, refs, loras (see below).
// Returns [width, height, pixels (ARGB)...], or null (nativeLastError says why; "" when cancelled).
// With "frames" above 0 (Wan), a video: [width, height, frames, fps, pixels of each frame...].
JNIEXPORT jintArray JNICALL
Java_app_offlineai_chat_engine_PictureEngine_nativeGenerate(JNIEnv * env, jclass, jbyteArray jrequest, jobject listener) {
    std::lock_guard<std::mutex> lock(g_mu);
    g_error.clear();
    if (!g_ctx) {
        g_error = "No picture model is loaded.";
        return nullptr;
    }
    json req;
    try {
        req = json::parse(from_bytes(env, jrequest));
    } catch (...) {
        g_error = "Bad request.";
        return nullptr;
    }
    const std::string prompt = req.value("prompt", std::string());
    const std::string negative = req.value("negative", std::string());
    const std::string sampler = req.value("sampler", std::string());
    const std::string scheduler = req.value("scheduler", std::string());

    Listener l;
    if (listener) {
        jclass cls = env->GetObjectClass(listener);
        l.env = env;
        l.obj = listener;
        l.progress = env->GetMethodID(cls, "onProgress", "(Ljava/lang/String;JJ)V");
        l.preview = env->GetMethodID(cls, "onPreview", "(II[I)V");
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (!l.progress || !l.preview) listener = nullptr;
    }
    t_listener = listener ? &l : nullptr;
    sd_set_generation_progress_callback(g_ctx, listener ? progress_cb : nullptr, nullptr);
    sd_set_preview_callback(listener && req.value("preview", true) ? preview_cb : nullptr, PREVIEW_PROJ, 1, true, false, nullptr);

    sd_img_gen_params_t gp;
    sd_img_gen_params_init(&gp);
    gp.prompt = prompt.c_str();
    gp.negative_prompt = negative.c_str();
    gp.width = req.value("width", 512);
    gp.height = req.value("height", 512);
    gp.seed = req.value("seed", (int64_t) 42);
    gp.batch_count = 1;
    gp.sample_params.sample_steps = req.value("steps", 4);
    gp.sample_params.guidance.txt_cfg = req.value("cfg", 1.0f);
    if (!sampler.empty()) {
        const sample_method_t m = str_to_sample_method(sampler.c_str());
        if (m != SAMPLE_METHOD_COUNT) gp.sample_params.sample_method = m;
    }
    if (!scheduler.empty()) {
        const scheduler_t sc = str_to_scheduler(scheduler.c_str());
        if (sc != SCHEDULER_COUNT) gp.sample_params.scheduler = sc;
    }
    if (req.contains("clip_skip")) gp.clip_skip = req.value("clip_skip", -1);

    // starting from a photo: "init" (the picture is redrawn from it; "strength" is how much
    // changes, 0 to 1) or "refs" (the photos an editing model such as FLUX.2 klein looks at)
    Raw init;
    std::vector<Raw> refs;
    std::vector<sd_image_t> ref_images;
    if (req.contains("init")) {
        if (!read_raw(req["init"], init)) {
            g_error = "The photo to start from could not be read.";
            t_listener = nullptr;
            return nullptr;
        }
        gp.init_image = init.im;
        gp.strength = req.value("strength", 0.6f);
    }
    if (req.contains("refs") && req["refs"].is_array()) {
        refs.resize(req["refs"].size());
        for (size_t i = 0; i < refs.size(); i++) {
            if (!read_raw(req["refs"][i], refs[i])) {
                g_error = "The photo to start from could not be read.";
                t_listener = nullptr;
                return nullptr;
            }
            ref_images.push_back(refs[i].im);
        }
        gp.ref_images = ref_images.data();
        gp.ref_images_count = (int) ref_images.size();
    }
    // LoRAs: [{"path": ..., "weight": 0.8}, ...]
    std::vector<std::string> lora_paths;
    std::vector<sd_lora_t> loras;
    if (req.contains("loras") && req["loras"].is_array()) {
        for (const auto & lj : req["loras"]) {
            if (!lj.is_object()) continue;
            const std::string lp = lj.value("path", std::string());
            if (lp.empty()) continue;
            lora_paths.push_back(lp);
        }
        size_t k = 0;
        for (const auto & lj : req["loras"]) {
            if (!lj.is_object() || lj.value("path", std::string()).empty()) continue;
            sd_lora_t lr{};
            lr.is_high_noise = false;
            lr.multiplier = lj.value("weight", 1.0f);
            lr.path = lora_paths[k++].c_str();
            loras.push_back(lr);
        }
        gp.loras = loras.empty() ? nullptr : loras.data();
        gp.lora_count = (uint32_t) loras.size();
    }

    // decoding the picture in tiles keeps the memory it needs small on a phone. The library's
    // default (256 px tiles overlapping by half) decodes a 512 px picture 2.25 times over; 320 px
    // tiles overlapping by a fifth, 1.56 times, still with no seams.
    if (req.value("tiled", false)) {
        gp.vae_tiling_params.enabled = true;
        gp.vae_tiling_params.tile_size_w = gp.vae_tiling_params.tile_size_h = 320;
        gp.vae_tiling_params.target_overlap = 0.2f;
    }

    // "skip": forecast steps that change little instead of running them (Spectrum, for UNet and
    // DiT models alike); only worth it with many steps, so it starts after a few real ones
    if (req.value("skip", false) && gp.sample_params.sample_steps >= 10) {
        sd_cache_params_init(&gp.cache);
        gp.cache.mode = SD_CACHE_SPECTRUM;
        gp.cache.spectrum_warmup_steps = std::max(3, gp.sample_params.sample_steps / 5);
    }

    const int frames = req.value("frames", 0);
    if (frames > 0) {
        sd_vid_gen_params_t vp;
        sd_vid_gen_params_init(&vp);
        vp.prompt = prompt.c_str();
        vp.negative_prompt = negative.c_str();
        vp.width = gp.width;
        vp.height = gp.height;
        vp.seed = gp.seed;
        vp.video_frames = frames;
        vp.sample_params = gp.sample_params;
        vp.loras = gp.loras;
        vp.lora_count = gp.lora_count;
        vp.cache = gp.cache;
        const float shift = req.value("shift", 0.0f);
        if (shift > 0) vp.sample_params.flow_shift = shift;
        // every frame is decoded at once: whole, 17 frames of 480 x 272 took 4.3 GB; in 256 px
        // tiles 33 frames took 4.0 GB, in 128 px tiles 1.15 GB, faster and the same to the eye
        vp.vae_tiling_params.enabled = true;
        vp.vae_tiling_params.tile_size_w = vp.vae_tiling_params.tile_size_h = 128;
        vp.vae_tiling_params.target_overlap = 0.2f;
        g_busy.store(true);
        sd_cancel_generation(g_ctx, SD_CANCEL_RESET);
        sd_video_generation_result_t * vres = nullptr;
        const bool vok = generate_video(g_ctx, &vp, &vres);
        g_busy.store(false);
        sd_set_generation_progress_callback(g_ctx, nullptr, nullptr);
        sd_set_preview_callback(nullptr, PREVIEW_NONE, 1, true, false, nullptr);
        t_listener = nullptr;
        if (!vok || !vres || vres->frame_count < 1 || !vres->frames || !vres->frames[0].data) {
            if (vres) free_sd_video_generation_result(vres);
            if (g_error.empty() && vok) g_error = "The video model made nothing.";
            return nullptr;
        }
        const uint32_t w = vres->frames[0].width, h = vres->frames[0].height;
        const size_t per = (size_t) w * h;
        std::vector<jint> vbuf(4 + per * (size_t) vres->frame_count);
        vbuf[0] = (jint) w;
        vbuf[1] = (jint) h;
        vbuf[2] = (jint) vres->frame_count;
        vbuf[3] = (jint) (vres->fps > 0 ? vres->fps : 16);
        for (int k = 0; k < vres->frame_count; k++) {
            const sd_image_t & im = vres->frames[k];
            jint * dst = vbuf.data() + 4 + per * (size_t) k;
            for (size_t i = 0; i < per; i++) {
                const uint8_t * s = im.data ? im.data + i * im.channel : nullptr;
                const int r = s ? s[0] : 0, g = s && im.channel > 1 ? s[1] : r, b = s && im.channel > 2 ? s[2] : r;
                dst[i] = (jint) (0xFF000000u | (uint32_t) (r << 16) | (uint32_t) (g << 8) | (uint32_t) b);
            }
        }
        free_sd_video_generation_result(vres);
        jintArray vout = env->NewIntArray((jsize) vbuf.size());
        if (vout) env->SetIntArrayRegion(vout, 0, (jsize) vbuf.size(), vbuf.data());
        return vout;
    }

    g_busy.store(true);
    sd_cancel_generation(g_ctx, SD_CANCEL_RESET);
    sd_image_generation_result_t * res = nullptr;
    const bool ok = generate_image(g_ctx, &gp, &res);
    g_busy.store(false);
    sd_set_generation_progress_callback(g_ctx, nullptr, nullptr);
    sd_set_preview_callback(nullptr, PREVIEW_NONE, 1, true, false, nullptr);
    t_listener = nullptr;

    if (!ok || !res || res->count < 1 || !res->items[0].image.data) {
        if (res) free_sd_image_generation_result(res);
        if (g_error.empty() && ok) g_error = "The picture model made nothing.";
        return nullptr;
    }
    const sd_image_t & im = res->items[0].image;
    const int n = (int) (im.width * im.height);
    std::vector<jint> buf((size_t) n + 2);
    buf[0] = (jint) im.width;
    buf[1] = (jint) im.height;
    for (int i = 0; i < n; i++) {
        const uint8_t * s = im.data + (size_t) i * im.channel;
        const int r = s[0], g = im.channel > 1 ? s[1] : s[0], b = im.channel > 2 ? s[2] : s[0];
        buf[(size_t) i + 2] = (jint) (0xFF000000u | (uint32_t) (r << 16) | (uint32_t) (g << 8) | (uint32_t) b);
    }
    free_sd_image_generation_result(res);
    jintArray out = env->NewIntArray((jsize) buf.size());
    if (out) env->SetIntArrayRegion(out, 0, (jsize) buf.size(), buf.data());
    return out;
}

// Tiles done and in all while a picture is being made bigger, as (done << 32) | total.
JNIEXPORT jlong JNICALL
Java_app_offlineai_chat_engine_PictureEngine_nativeUpscaleProgress(JNIEnv *, jclass) {
    return ((jlong) g_up_done.load() << 32) | (jlong) (uint32_t) g_up_total.load();
}

// Makes a picture bigger with an ESRGAN model (4x for Real-ESRGAN). [jspec] is JSON: "model" (the
// .pth or .safetensors file) and the picture as raw RGB: "path", "width", "height". Returns
// [width, height, pixels...] or null (why: nativeLastError).
JNIEXPORT jintArray JNICALL
Java_app_offlineai_chat_engine_PictureEngine_nativeUpscale(JNIEnv * env, jclass, jbyteArray jspec, jint threads) {
    std::lock_guard<std::mutex> lock(g_mu);
    g_error.clear();
    const json spec = json::parse(from_bytes(env, jspec), nullptr, false);
    Raw raw;
    if (spec.is_discarded() || !read_raw(spec, raw)) {
        g_error = "The picture could not be read.";
        return nullptr;
    }
    const std::string model = spec.value("model", std::string());
    // tiles keep the memory small: a 512 px picture in 128 px tiles needs well under 1 GB
    upscaler_ctx_t * up = model.empty() ? nullptr : new_upscaler_ctx(model.c_str(), false, threads > 0 ? threads : 4, 128, nullptr, nullptr);
    if (!up) {
        if (g_error.empty()) g_error = "The model that makes pictures bigger could not be loaded.";
        return nullptr;
    }
    const int factor = std::max(1, get_upscale_factor(up));
    sd_image_generation_result_t * res = nullptr;
    g_up_done.store(0);
    g_up_total.store(0);
    sd_set_progress_callback(upscale_progress, nullptr);
    g_busy.store(true);
    const bool ok = upscale(up, raw.im, (uint32_t) factor, &res);
    g_busy.store(false);
    sd_set_progress_callback(nullptr, nullptr);
    free_upscaler_ctx(up);
    if (!ok || !res || res->count < 1 || !res->items[0].image.data) {
        if (res) free_sd_image_generation_result(res);
        if (g_error.empty()) g_error = "The picture could not be made bigger.";
        return nullptr;
    }
    const sd_image_t & im = res->items[0].image;
    const size_t n = (size_t) im.width * im.height;
    jintArray out = env->NewIntArray((jsize) (n + 2));
    if (out) {
        std::vector<jint> row(im.width);
        const jint head[2] = {(jint) im.width, (jint) im.height};
        env->SetIntArrayRegion(out, 0, 2, head);
        for (uint32_t y = 0; y < im.height; y++) {
            for (uint32_t x = 0; x < im.width; x++) {
                const uint8_t * s = im.data + ((size_t) y * im.width + x) * im.channel;
                const int r = s[0], g = im.channel > 1 ? s[1] : s[0], b = im.channel > 2 ? s[2] : s[0];
                row[x] = (jint) (0xFF000000u | (uint32_t) (r << 16) | (uint32_t) (g << 8) | (uint32_t) b);
            }
            env->SetIntArrayRegion(out, (jsize) (2 + (size_t) y * im.width), (jsize) im.width, row.data());
        }
    }
    free_sd_image_generation_result(res);
    return out;
}

}  // extern "C"
