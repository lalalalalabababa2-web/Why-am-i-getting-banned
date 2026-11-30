// Android audio for HumKiller: two AAudio streams (headphones out, mic in) whose real-time
// callbacks call straight into the shared DSP core, plus the JNI bindings the Kotlin UI uses.
//
// The mic is opened with the UNPROCESSED preset: the normal voice paths run noise suppression,
// and a steady hum is exactly what noise suppression removes.
//
// Latency: each callback notes the frame position it starts at and when it ran. A monitor thread
// lines those up with AAudio's timestamps - for Bluetooth they include the headset delay the
// Bluetooth stack knows about, the same figure video players use for lip sync - and tells the core
// how far ahead to play the tones. The raw numbers jitter by a burst or so; the core gets a median
// that only moves when the delay has really changed.
#include <aaudio/AAudio.h>
#include <android/log.h>
#include <jni.h>
#include <time.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <mutex>
#include <thread>
#include <vector>

#include "hk_core.h"

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "HumKiller", __VA_ARGS__)

namespace {

AAudioStream* g_out = nullptr;
AAudioStream* g_in = nullptr;
std::atomic<int> g_need_reopen{0};
std::mutex g_mu;                  // guards the streams and everything the monitor reads
std::condition_variable g_cv;     // wakes the monitor when streams open
int g_preset = 0;
bool g_inited = false;

int64_t now_ns() {
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

// Where a callback started (frame position) and when, written by the audio thread, read by the
// monitor. A sequence counter instead of a lock: the audio thread never waits.
struct Mark {
    std::atomic<uint32_t> seq{0};
    std::atomic<int64_t> frame{-1}, ns{0};
    void put(int64_t f, int64_t t) {
        seq.fetch_add(1, std::memory_order_acq_rel);   // odd: being written
        frame.store(f, std::memory_order_relaxed);
        ns.store(t, std::memory_order_relaxed);
        seq.fetch_add(1, std::memory_order_release);   // even: done
    }
    bool get(int64_t& f, int64_t& t) const {
        for (int tries = 0; tries < 4; tries++) {
            const uint32_t a = seq.load(std::memory_order_acquire);
            if (a & 1) continue;
            f = frame.load(std::memory_order_relaxed);
            t = ns.load(std::memory_order_relaxed);
            std::atomic_thread_fence(std::memory_order_acquire);
            if (seq.load(std::memory_order_relaxed) == a) return f >= 0;
        }
        return false;
    }
    void clear() { put(-1, 0); }
};
Mark g_out_mark, g_in_mark;

aaudio_data_callback_result_t out_cb(AAudioStream* s, void*, void* data, int32_t frames) {
    // Called before AAudio counts this buffer as written: this is the position of its first frame.
    g_out_mark.put(AAudioStream_getFramesWritten(s), now_ns());
    hk_render(static_cast<float*>(data), frames, AAudioStream_getChannelCount(s));
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

aaudio_data_callback_result_t in_cb(AAudioStream* s, void*, void* data, int32_t frames) {
    // Some paths count the buffer as read before the callback, some after; either way it's the same
    // offset for the life of the stream, and only changes in the delay matter.
    g_in_mark.put(AAudioStream_getFramesRead(s), now_ns());
    hk_capture(static_cast<const float*>(data), frames, AAudioStream_getChannelCount(s));
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

// ---- latency monitor

constexpr int LAT_WINDOW = 30;          // samples (3 s at 10 Hz) the median is taken over
constexpr int LAT_MIN = 15;             // before the first value is passed on
constexpr double LAT_MOVE_S = 0.0025;   // a change smaller than this is jitter, not a new delay
constexpr int LAT_HOLD = 10;            // ...and it has to hold for a second

struct LatTrack {
    std::vector<double> win;
    double applied = 0, raw = 0;
    bool valid = false;
    int off = 0;
    void reset() { win.clear(); applied = raw = 0; valid = false; off = 0; }
    void add(double v) {
        raw = v;
        win.push_back(v);
        if ((int)win.size() > LAT_WINDOW) win.erase(win.begin());
    }
    // true when the value passed to the core should change
    bool update() {
        if ((int)win.size() < LAT_MIN) return false;
        std::vector<double> w = win;
        std::nth_element(w.begin(), w.begin() + w.size() / 2, w.end());
        const double med = w[w.size() / 2];
        if (!valid) { applied = med; valid = true; return true; }
        off = std::fabs(med - applied) > LAT_MOVE_S ? off + 1 : 0;
        if (off < LAT_HOLD) return false;
        applied = med;
        off = 0;
        return true;
    }
};
LatTrack g_lat_out, g_lat_in;

// Output: when the frame a callback started at gets presented, minus when that callback ran.
// Input: when a callback ran, minus when its first frame was captured. Needs g_mu.
bool sample_latency(AAudioStream* st, const Mark& m, bool output, double& out) {
    int64_t f_cb, t_cb, f_ts, t_ts;
    if (!st || !m.get(f_cb, t_cb)) return false;
    if (AAudioStream_getTimestamp(st, CLOCK_MONOTONIC, &f_ts, &t_ts) != AAUDIO_OK) return false;
    const double rate = AAudioStream_getSampleRate(st);
    if (rate <= 0) return false;
    const double t_frame = (double)t_ts + (double)(f_cb - f_ts) * 1e9 / rate;   // that frame at the speaker / mic
    const double l = (output ? t_frame - (double)t_cb : (double)t_cb - t_frame) * 1e-9;
    if (!(l > -0.005 && l < 1.5)) return false;   // a timestamp from before a reset, or nonsense
    out = std::max(0.0, l);
    return true;
}

void monitor() {
    std::unique_lock<std::mutex> lk(g_mu);
    for (;;) {
        g_cv.wait(lk, [] { return g_out != nullptr; });
        double v;
        if (sample_latency(g_out, g_out_mark, true, v)) g_lat_out.add(v);
        if (sample_latency(g_in, g_in_mark, false, v)) g_lat_in.add(v);
        const bool ch_out = g_lat_out.update();
        const bool ch_in = g_lat_in.update();
        if (ch_out || ch_in) {
            hk_set_latency(g_lat_out.valid ? g_lat_out.applied : 0.0, g_lat_in.valid ? g_lat_in.applied : 0.0);
            LOG("latency: out %.1f ms, in %.1f ms", g_lat_out.applied * 1e3, g_lat_in.applied * 1e3);
        }
        g_cv.wait_for(lk, std::chrono::milliseconds(100));
    }
}

// A device went away (dongle unplugged, Bluetooth dropped). Streams can't be reopened from
// this callback, so flag it; the UI's poll loop reopens.
void err_cb(AAudioStream*, void*, aaudio_result_t err) {
    LOG("stream error %d", (int)err);
    g_need_reopen.store(1);
}

aaudio_result_t open_stream(bool output, int32_t device, int32_t preset, AAudioStream** out) {
    AAudioStreamBuilder* b = nullptr;
    aaudio_result_t r = AAudio_createStreamBuilder(&b);
    if (r != AAUDIO_OK) return r;
    AAudioStreamBuilder_setDirection(b, output ? AAUDIO_DIRECTION_OUTPUT : AAUDIO_DIRECTION_INPUT);
    if (device > 0) AAudioStreamBuilder_setDeviceId(b, device);
    AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(b, output ? 2 : 1);
    AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    if (output) {
        AAudioStreamBuilder_setUsage(b, AAUDIO_USAGE_MEDIA);
        AAudioStreamBuilder_setContentType(b, AAUDIO_CONTENT_TYPE_MUSIC);
    } else {
        AAudioStreamBuilder_setInputPreset(b, preset);
    }
    AAudioStreamBuilder_setDataCallback(b, output ? out_cb : in_cb, nullptr);
    AAudioStreamBuilder_setErrorCallback(b, err_cb, nullptr);
    r = AAudioStreamBuilder_openStream(b, out);
    AAudioStreamBuilder_delete(b);
    return r;
}

void close_streams() {
    if (g_in) {
        AAudioStream_requestStop(g_in);
        AAudioStream_close(g_in);   // the capture callback is done after this...
        g_in = nullptr;
    }
    hk_set_input_active(0);         // ...so nothing re-publishes ANC weights after they're zeroed
    if (g_out) {
        AAudioStream_requestStop(g_out);
        AAudioStream_close(g_out);
        g_out = nullptr;
    }
}

void reset_latency() {
    g_out_mark.clear();
    g_in_mark.clear();
    g_lat_out.reset();
    g_lat_in.reset();
    hk_set_latency(0, 0);   // until the new streams have been measured
}

// 0: both running. 1: headphones running, mic failed or not requested. <0: headphones failed.
int open_all(int out_dev, int in_dev, bool mic) {
    std::lock_guard<std::mutex> lk(g_mu);
    close_streams();
    reset_latency();
    g_need_reopen.store(0);

    AAudioStream* o = nullptr;
    aaudio_result_t r = open_stream(true, out_dev, 0, &o);
    if (r != AAUDIO_OK) {
        LOG("output open failed: %s", AAudio_convertResultToText(r));
        return -1;
    }
    hk_set_output_rate(AAudioStream_getSampleRate(o));
    if ((r = AAudioStream_requestStart(o)) != AAUDIO_OK) {
        LOG("output start failed: %s", AAudio_convertResultToText(r));
        AAudioStream_close(o);
        return -2;
    }
    g_out = o;
    g_cv.notify_all();
    LOG("output: device %d, %d Hz, %d ch, burst %d, %s", AAudioStream_getDeviceId(o), AAudioStream_getSampleRate(o),
        AAudioStream_getChannelCount(o), AAudioStream_getFramesPerBurst(o),
        AAudioStream_getPerformanceMode(o) == AAUDIO_PERFORMANCE_MODE_LOW_LATENCY ? "low latency" : "normal path");
    if (!mic) return 1;

    AAudioStream* i = nullptr;
    int preset = AAUDIO_INPUT_PRESET_UNPROCESSED;
    r = open_stream(false, in_dev, preset, &i);
    if (r != AAUDIO_OK) {   // not every phone offers an unprocessed mic; this one skips the noise suppressor too
        preset = AAUDIO_INPUT_PRESET_VOICE_RECOGNITION;
        r = open_stream(false, in_dev, preset, &i);
    }
    if (r != AAUDIO_OK) {
        LOG("input open failed: %s", AAudio_convertResultToText(r));
        return 1;
    }
    g_preset = preset;
    hk_set_input_rate(AAudioStream_getSampleRate(i));
    hk_set_input_active(1);
    if ((r = AAudioStream_requestStart(i)) != AAUDIO_OK) {
        LOG("input start failed: %s", AAudio_convertResultToText(r));
        AAudioStream_close(i);
        hk_set_input_active(0);
        return 1;
    }
    g_in = i;
    LOG("input: device %d, %d Hz, %d ch, preset %d", AAudioStream_getDeviceId(i), AAudioStream_getSampleRate(i),
        AAudioStream_getChannelCount(i), preset);
    return 0;
}

}  // namespace

#define JNI(ret, name) extern "C" JNIEXPORT ret JNICALL Java_app_humkiller_Native_##name

JNI(void, init)(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lk(g_mu);
    if (!g_inited) {
        hk_init();
        std::thread(monitor).detach();   // sleeps while nothing is open
        g_inited = true;
    }
}

JNI(jint, open)(JNIEnv*, jclass, jint out_dev, jint in_dev, jboolean mic) { return open_all(out_dev, in_dev, mic); }

JNI(void, close)(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lk(g_mu);
    close_streams();
    reset_latency();
}

JNI(jboolean, needsReopen)(JNIEnv*, jclass) { return g_need_reopen.load() != 0; }
JNI(jint, inputPreset)(JNIEnv*, jclass) { return g_in ? g_preset : 0; }
JNI(jint, outputDeviceId)(JNIEnv*, jclass) { return g_out ? AAudioStream_getDeviceId(g_out) : 0; }
JNI(jint, inputDeviceId)(JNIEnv*, jclass) { return g_in ? AAudioStream_getDeviceId(g_in) : 0; }

JNI(void, setMode)(JNIEnv*, jclass, jint m) { hk_set_mode(m); }
JNI(void, setArmed)(JNIEnv*, jclass, jboolean a) { hk_set_armed(a ? 1 : 0); }
JNI(void, setFundamental)(JNIEnv*, jclass, jdouble hz) { hk_set_fundamental(hz); }
JNI(void, setHarmonic)(JNIEnv*, jclass, jint k, jboolean en, jfloat level, jfloat phase) {
    hk_set_harmonic(k, en ? 1 : 0, level, phase);
}
JNI(void, setMaster)(JNIEnv*, jclass, jfloat g) { hk_set_master(g); }
JNI(void, ancRestart)(JNIEnv*, jclass) { hk_anc_restart(); }
JNI(void, findStart)(JNIEnv*, jclass) { hk_find_start(); }

// [mode, armed, input_active, freq, locked, anc_state, anc_error, find_state, input_rms_db, dither_floor_db,
//  latency_ms, loop_delay_ms, tones_on, hum_present]
JNI(void, status)(JNIEnv* env, jclass, jdoubleArray out) {
    hk_status s;
    hk_get_status(&s);
    const jdouble v[14] = {(double)s.mode,      (double)s.armed,     (double)s.input_active, s.freq,
                           (double)s.locked,    (double)s.anc_state, (double)s.anc_error,    (double)s.find_state,
                           s.input_rms_db,      s.dither_floor_db,   s.latency_ms,           s.loop_delay_ms,
                           (double)s.tones_on,  (double)s.hum_present};
    env->SetDoubleArrayRegion(out, 0, 14, v);
}

// [output ms, input ms] as passed to the core (0 = not measured yet), then the latest raw readings
JNI(void, latency)(JNIEnv* env, jclass, jdoubleArray out) {
    std::lock_guard<std::mutex> lk(g_mu);
    const jdouble v[4] = {g_lat_out.valid ? g_lat_out.applied * 1e3 : 0.0, g_lat_in.valid ? g_lat_in.applied * 1e3 : 0.0,
                          g_lat_out.raw * 1e3, g_lat_in.raw * 1e3};
    env->SetDoubleArrayRegion(out, 0, 4, v);
}

// per harmonic: [mic_db, snr_db, reduction_db, out_db, out_phase_deg, anc_active, held, muted] x HK_MAX_HARMONICS
JNI(void, harmonics)(JNIEnv* env, jclass, jfloatArray out) {
    constexpr int F = 8;
    jfloat v[HK_MAX_HARMONICS * F];
    for (int k = 0; k < HK_MAX_HARMONICS; k++) {
        hk_harmonic_status h;
        hk_get_harmonic(k, &h);
        jfloat* p = v + k * F;
        p[0] = h.mic_db;
        p[1] = h.snr_db;
        p[2] = h.reduction_db;
        p[3] = h.out_db;
        p[4] = h.out_phase_deg;
        p[5] = (float)h.anc_active;
        p[6] = (float)h.held;
        p[7] = (float)h.muted;
    }
    env->SetFloatArrayRegion(out, 0, HK_MAX_HARMONICS * F, v);
}

JNI(jint, maxHarmonics)(JNIEnv*, jclass) { return HK_MAX_HARMONICS; }

// [ok, f0, prominence x 4]. Runs an FFT: call it off the main thread.
JNI(void, findCompute)(JNIEnv* env, jclass, jdoubleArray out) {
    hk_find_result r;
    hk_find_compute(&r);
    jdouble v[2 + HK_MAX_HARMONICS] = {(double)r.ok, r.f0};
    for (int k = 0; k < HK_MAX_HARMONICS; k++) v[2 + k] = r.prominence_db[k];
    env->SetDoubleArrayRegion(out, 0, 2 + HK_MAX_HARMONICS, v);
}
