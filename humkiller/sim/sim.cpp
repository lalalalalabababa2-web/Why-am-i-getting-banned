// Offline test bench for the HumKiller core: a simulated room, headphones and mics, driven through
// the same hk_render / hk_capture calls the real audio callbacks make, with mismatched buffer sizes,
// output and input latency, broadband noise, a wandering mains hum and optional clock drift.
// Bluetooth headphones are the same headphones with a 250 ms delay that the headset's own clock
// stretches and its buffer re-syncs.
//
// Build & run:  ./build.sh sim   (or: c++ -std=c++17 -O2 sim/sim.cpp core/hk_core.cpp -o build/sim && ./build/sim)
#include "../core/hk_core.h"

#include <cmath>
#include <complex>
#include <cstdio>
#include <cstdlib>
#include <deque>
#include <functional>
#include <random>
#include <string>
#include <sys/wait.h>
#include <unistd.h>
#include <vector>

using cpx = std::complex<double>;
constexpr int K = HK_MAX_HARMONICS;
constexpr double TAU = 6.283185307179586;

struct Biquad {
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0, z1 = 0, z2 = 0;
    static Biquad hpf(double fc, double fs) {
        double w = TAU * fc / fs, c = std::cos(w), al = std::sin(w) / (2 * 0.7071);
        Biquad q;
        double a0 = 1 + al;
        q.b0 = (1 + c) / 2 / a0; q.b1 = -(1 + c) / a0; q.b2 = (1 + c) / 2 / a0;
        q.a1 = -2 * c / a0; q.a2 = (1 - al) / a0;
        return q;
    }
    static Biquad lpf(double fc, double fs) {
        double w = TAU * fc / fs, c = std::cos(w), al = std::sin(w) / (2 * 0.7071);
        Biquad q;
        double a0 = 1 + al;
        q.b0 = (1 - c) / 2 / a0; q.b1 = (1 - c) / a0; q.b2 = (1 - c) / 2 / a0;
        q.a1 = -2 * c / a0; q.a2 = (1 - al) / a0;
        return q;
    }
    static Biquad notch(double fc, double q, double fs) {
        double w = TAU * fc / fs, c = std::cos(w), al = std::sin(w) / (2 * q);
        Biquad n;
        double a0 = 1 + al;
        n.b0 = 1 / a0; n.b1 = -2 * c / a0; n.b2 = 1 / a0;
        n.a1 = -2 * c / a0; n.a2 = (1 - al) / a0;
        return n;
    }
    double run(double x) {
        double y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return y;
    }
};

struct Config {
    double fs = 48000;
    double f_hum = 60.013, wander = 0.01, wander_period = 40;   // mains wanders +-0.01 Hz
    double hum_amp[K] = {0.02, 0.012, 0.006, 0.0};
    double hum_ph[K] = {0.3, 1.1, -0.7, 0.0};
    double isolation = 0.4;          // passive earcup attenuation of the hum at low frequencies
    double sec_gain = 0.5;           // headphone driver -> in-cup mic
    double sec_delay = 0.012;        // output latency + acoustics, seconds
    double drift_ppm = 0;            // output clock vs input clock
    double resync_ms = 0;            // Bluetooth: the headset's buffer drops this much once drift has piled it up
    double bt_wander_ms = 0, bt_wander_period = 9;   // Bluetooth: delay wobble from the headset's rate matching
    double in_latency = 0.005;
    double rep_out = -1, rep_in = -1;   // latency the platform reports (hk_set_latency); < 0 = none
    int render_block = 480, capture_block = 512;
    bool mic_in_cup = true;
    double room_noise = 0.005, ear_noise_frac = 0.3, self_noise = 3e-4;
    unsigned seed = 1;
};

struct World {
    Config c;
    long n = 0;
    double hum_phase = 0;   // cycles of the fundamental
    std::vector<float> rblock;
    int rpos = 0;
    std::vector<double> out_hist;
    std::deque<double> in_delay;
    std::vector<float> cbuf;
    Biquad hp, lp, nt;
    bool notch_on = false;   // the headphones stop reaching the ear at one frequency
    double extra_delay = 0;  // seconds, for "the cups moved"
    double hum_gain = 1;     // 0 = the hum has stopped (a fridge cycling off)
    std::mt19937 rng;
    std::normal_distribution<double> gauss{0.0, 1.0};
    double room_lp = 0, ear_lp = 0;

    // measurement
    bool measuring = false;
    cpx acc_tonal[K], acc_hum[K];

    explicit World(const Config& cfg) : c(cfg), rblock(cfg.render_block * 2), out_hist(1 << 17, 0.0), rng(cfg.seed) {
        hp = Biquad::hpf(35, c.fs);
        lp = Biquad::lpf(3000, c.fs);
        rpos = c.render_block;
        for (int i = 0; i < (int)std::lround(c.in_latency * c.fs); i++) in_delay.push_back(0);
    }
    double t() const { return n / c.fs; }
    double f_now() const { return c.f_hum + c.wander * std::sin(TAU * t() / c.wander_period); }

    void step() {
        if (rpos >= c.render_block) { hk_render(rblock.data(), c.render_block, 2); rpos = 0; }
        const double y = rblock[2 * rpos++];
        out_hist[n & 0x1FFFF] = y;

        // secondary path: fractional delay (drifts with the clock mismatch) + driver response
        double drift = c.drift_ppm * 1e-6 * n;   // samples
        if (c.resync_ms > 0) drift = std::fmod(drift, c.resync_ms * 1e-3 * c.fs);
        const double wob = c.bt_wander_ms * 1e-3 * c.fs * std::sin(TAU * t() / c.bt_wander_period);
        const double D = (c.sec_delay + extra_delay) * c.fs + drift + wob;
        const double pos = n - D;
        double sec = 0;
        if (pos >= 0) {
            const long i0 = (long)std::floor(pos);
            const double fr = pos - i0;
            sec = out_hist[i0 & 0x1FFFF] * (1 - fr) + out_hist[(i0 + 1) & 0x1FFFF] * fr;
        }
        sec = c.sec_gain * lp.run(hp.run(sec));
        if (notch_on) sec = nt.run(sec);

        const double f = f_now();
        double hum_room = 0, hum_ear = 0;
        for (int k = 0; k < K; k++) {
            hum_room += hum_gain * c.hum_amp[k] * std::cos(TAU * (k + 1) * hum_phase + c.hum_ph[k]);
            hum_ear += hum_gain * c.isolation * c.hum_amp[k] * std::cos(TAU * (k + 1) * (hum_phase - f * 0.0004) + c.hum_ph[k]);
        }
        room_lp += 0.06 * (gauss(rng) - room_lp);
        ear_lp += 0.06 * (gauss(rng) - ear_lp);
        const double room_noise = c.room_noise * 4.0 * room_lp;
        const double ear_noise = c.ear_noise_frac * room_noise + 0.3 * c.room_noise * 4.0 * ear_lp;

        const double ear_tonal = hum_ear + sec;
        const double mic = c.mic_in_cup ? ear_tonal + ear_noise + c.self_noise * gauss(rng)
                                        : hum_room + room_noise + 0.01 * sec + c.self_noise * gauss(rng);

        if (measuring) {
            for (int k = 0; k < K; k++) {
                const cpx e = std::polar(1.0, -TAU * (k + 1) * hum_phase);
                acc_tonal[k] += ear_tonal * e;
                acc_hum[k] += hum_ear * e;
            }
        }

        in_delay.push_back(mic);
        cbuf.push_back((float)in_delay.front());
        in_delay.pop_front();
        if ((int)cbuf.size() == c.capture_block) { hk_capture(cbuf.data(), c.capture_block, 1); cbuf.clear(); }

        hum_phase += f / c.fs;
        if (hum_phase >= 1) hum_phase -= 1;
        n++;
    }
    void run(double seconds) { const long end = n + (long)(seconds * c.fs); while (n < end) step(); }

    // tonal phasors at the ear over a window, referenced to the true hum phase
    void measure(double seconds, cpx* tonal, cpx* hum) {
        for (int k = 0; k < K; k++) acc_tonal[k] = acc_hum[k] = 0;
        measuring = true;
        const long m = (long)(seconds * c.fs);
        run(seconds);
        measuring = false;
        for (int k = 0; k < K; k++) { tonal[k] = acc_tonal[k] * (2.0 / m); hum[k] = acc_hum[k] * (2.0 / m); }
    }
    // dB of the hum left at the ear vs. no cancellation, per harmonic
    void reduction(double seconds, double* db) {
        cpx tn[K], hm[K];
        measure(seconds, tn, hm);
        for (int k = 0; k < K; k++) db[k] = std::abs(hm[k]) > 1e-9 ? 20 * std::log10(std::abs(tn[k]) / std::abs(hm[k])) : 0;
    }
};

static void setup(World& w, int mode, double f, int nharm) {
    hk_init();
    hk_set_output_rate(w.c.fs);
    hk_set_input_rate(w.c.fs);
    if (w.c.rep_out >= 0) hk_set_latency(w.c.rep_out, std::max(0.0, w.c.rep_in));
    hk_set_input_active(1);
    hk_set_mode(mode);
    hk_set_fundamental(f);
    for (int k = 0; k < K; k++) hk_set_harmonic(k, k < nharm, -80, 0);
    hk_set_master(1);
}

static void print_line(World& w, const char* tag, int nharm) {
    double db[K];
    w.reduction(1.0, db);
    hk_status st;
    hk_get_status(&st);
    std::printf("  t=%5.1fs %-10s f=%.4f (hum %.4f) locked=%d anc=%d err=%d delay=%.0fms |", w.t(), tag, st.freq, w.f_now(),
                st.locked, st.anc_state, st.anc_error, st.loop_delay_ms);
    for (int k = 0; k < nharm; k++) std::printf(" %6.1f", db[k]);
    std::printf(" dB\n");
}

static double worst(World& w, int nharm, double seconds) {
    double db[K];
    w.reduction(seconds, db);
    double m = -1e9;
    for (int k = 0; k < nharm; k++) m = std::max(m, db[k]);
    return m;
}

// Stand-in for someone tuning by ear: measures the ear directly, sets the level/phase that cancel.
static void oracle_tune(World& w, int nharm) {
    cpx tn[K], hm[K], D[K], E[K];
    hk_set_armed(0);
    w.run(0.3);
    w.measure(1.0, D, hm);
    const double p = 0.01;
    for (int k = 0; k < nharm; k++) hk_set_harmonic(k, 1, -40, 0);
    hk_set_armed(1);
    w.run(0.3);
    w.measure(1.0, E, tn);
    for (int k = 0; k < nharm; k++) {
        const cpx S = (E[k] - D[k]) / p;
        const cpx W = -D[k] / S;
        hk_set_harmonic(k, 1, (float)(20 * std::log10(std::abs(W))), (float)(std::arg(W) * 180 / M_PI));
    }
}

static int fails = 0;
static void check(bool ok, const char* what) {
    std::printf("  [%s] %s\n", ok ? "PASS" : "FAIL", what);
    if (!ok) fails++;
}

// ---------------------------------------------------------------------------------------------

static void scenario_anc(const char* title, Config c, double settle_s, double run_s,
                         std::function<void(World&, double)> events, double need_db, int nh = 3) {
    std::printf("\n== %s\n", title);
    World w(c);
    setup(w, HK_MODE_ANC, 60.0, nh);   // tuned 0.013 Hz off on purpose; the PLL has to find it
    hk_set_armed(1);
    double tt = 0;
    while (tt < run_s) {
        if (events) events(w, tt);
        print_line(w, "anc", nh);
        tt = w.t();
    }
    (void)settle_s;
    // steady state: 10 one-second windows. Mean is what you hear; worst catches blips.
    double pw = 0, worst_after = -1e9;
    for (int i = 0; i < 10; i++) {
        double db[K];
        w.reduction(1.0, db);
        for (int k = 0; k < nh; k++) { pw += std::pow(10.0, db[k] / 10) / (10.0 * nh); worst_after = std::max(worst_after, db[k]); }
    }
    const double mean_db = 10 * std::log10(pw);
    char msg[200];
    std::snprintf(msg, sizeof msg, "last 10 s: mean %.1f dB (need -%.0f), worst 1-s window %.1f dB (need -%.0f)", mean_db, need_db,
                  worst_after, need_db - 8);
    check(mean_db <= -need_db && worst_after <= -(need_db - 8), msg);
}

// Tuned once (by the oracle), then left alone. The check is on the worst 1-second reading of the
// hold, every 10 s: a tuning that's fine at the end but slid out of line on the way is no good.
static void scenario_lock(const char* title, Config c, int mode, double hold_s, double need_db, bool expect_pass,
                          std::function<void(World&, double)> events = nullptr) {
    std::printf("\n== %s\n", title);
    World w(c);
    const int nh = 3;
    setup(w, mode, 60.0, nh);
    hk_set_armed(1);
    w.run(4.0);   // let the PLL grab the hum
    oracle_tune(w, nh);
    double first = worst(w, nh, 1.0), worst_hold = -1e9;
    std::printf("  right after tuning: worst harmonic %.1f dB\n", first);
    for (double t = 0; t < hold_s; t += 10) {
        for (int i = 0; i < 9; i++) {
            if (events) events(w, t + i);
            w.run(1.0);
        }
        const double v = worst(w, nh, 1.0);
        worst_hold = std::max(worst_hold, v);
        hk_status st;
        hk_get_status(&st);
        std::printf("  +%3.0fs: worst harmonic %6.1f dB  f=%.4f hum=%.4f locked=%d\n", t + 10, v, st.freq, w.f_now(), st.locked);
    }
    char msg[200];
    std::snprintf(msg, sizeof msg, "%s %.0f dB through %.0f s (worst reading %.1f dB)",
                  expect_pass ? "held at least" : "expected to lose", need_db, hold_s, worst_hold);
    check(expect_pass ? worst_hold <= -need_db : worst_hold > -need_db, msg);
}

// The hum stops for a while (a fridge cycling off) and comes back. While it's off, whatever tones
// are still playing are all you hear - that's the ringing - so they have to fade. When the hum is
// back, cancelling has to pick up again on its own: no tuning again, no measuring again.
static void scenario_hum_gap(const char* title, Config c, int mode, double off_s, double ring_db, double need_db) {
    std::printf("\n== %s\n", title);
    World w(c);
    const int nh = 3;
    setup(w, mode, 60.0, nh);
    hk_set_armed(1);
    if (mode == HK_MODE_LOCK) {
        w.run(4.0);
        oracle_tune(w, nh);
        w.run(10.0);
    } else {
        w.run(25.0);
    }
    cpx tn[K], hm[K];
    w.measure(1.0, tn, hm);
    double ref[K];
    for (int k = 0; k < nh; k++) ref[k] = std::abs(hm[k]);
    const double before = worst(w, nh, 1.0);
    bool recal = false;
    auto run_watch = [&](double sec) {
        for (double t = 0; t < sec - 1e-9; t += 0.25) {
            w.run(0.25);
            hk_status st;
            hk_get_status(&st);
            if (mode == HK_MODE_ANC && st.anc_state != HK_ANC_RUNNING) recal = true;
        }
    };
    w.hum_gain = 0;
    run_watch(2.0);   // allowed to fade
    w.measure(off_s - 2.0, tn, hm);
    double ring = -1e9;
    for (int k = 0; k < nh; k++) ring = std::max(ring, 20 * std::log10(std::max(std::abs(tn[k]), 1e-12) / ref[k]));
    hk_status st;
    hk_get_status(&st);
    std::printf("  before %.1f dB; hum off: tones at the ear %.1f dB re. the hum, tones_on=%d hum_present=%d\n", before, ring,
                st.tones_on, st.hum_present);
    w.hum_gain = 1;
    run_watch(3.0);   // allowed to pick up again
    const double after = worst(w, nh, 2.0);
    hk_get_status(&st);
    std::printf("  hum back: worst harmonic %.1f dB, tones_on=%d%s\n", after, st.tones_on, recal ? ", re-measured" : "");
    char msg[200];
    std::snprintf(msg, sizeof msg, "no ringing while the hum is off: tones %.1f dB re. the hum (need -%.0f)", ring, ring_db);
    check(ring <= -ring_db, msg);
    std::snprintf(msg, sizeof msg, "cancelling again 3 s after it's back: %.1f dB (need -%.0f)%s", after, need_db,
                  mode == HK_MODE_ANC ? ", without re-measuring" : "");
    check(after <= -need_db && !recal, msg);
}

// Cancelling at one tone quietly stops working - nothing loud enough for the watchdog: here the
// headphones stop reaching the ear at 180 Hz. It has to notice on its own, re-measure once, find it
// can't get that tone to the mic any more and stop playing it, and keep cancelling the others.
static void scenario_auto_remeasure() {
    std::printf("\n== ANC: cancelling at 180 Hz stops working at 20 s (re-measures by itself, drops that tone)\n");
    Config c;
    World w(c);
    const int nh = 3;
    setup(w, HK_MODE_ANC, 60.0, nh);
    hk_set_armed(1);
    w.run(20.0);
    w.nt = Biquad::notch(3 * 60.013, 4.0, c.fs);
    w.notch_on = true;
    bool recal = false;
    for (int i = 0; i < 100; i++) {
        w.run(0.4);
        hk_status st;
        hk_get_status(&st);
        if (st.anc_state == HK_ANC_CALIBRATING) recal = true;
    }
    hk_harmonic_status h3;
    hk_get_harmonic(2, &h3);
    double db[K];
    w.reduction(2.0, db);
    hk_status st;
    hk_get_status(&st);
    std::printf("  t=%.0fs re-measured=%d anc=%d; 180 Hz tone %s (%.0f dBFS); 60/120 Hz %.1f / %.1f dB\n", w.t(), recal, st.anc_state,
                h3.anc_active ? "still playing" : "off", h3.out_db, db[0], db[1]);
    check(recal && !h3.anc_active && h3.out_db < -100, "re-measured on its own and stopped playing the tone it can't cancel");
    check(st.anc_state == HK_ANC_RUNNING && std::max(db[0], db[1]) <= -15, "still cancelling 60 and 120 Hz (need -15)");
}

// One finder run on 1.4 s of tones + noise; returns the result.
static hk_find_result find_once(const std::vector<std::pair<double, double>>& tones, double noise, unsigned seed) {
    hk_init();
    hk_set_input_rate(48000);
    hk_set_input_active(1);
    hk_set_mode(HK_MODE_LOCK);
    std::mt19937 rng(seed);
    std::normal_distribution<double> g(0, 1);
    hk_find_start();
    std::vector<float> buf(512);
    double lp = 0;
    long n = 0;
    hk_status st;
    do {
        for (auto& x : buf) {
            double v = 0;
            for (auto& t : tones) v += t.second * std::cos(TAU * t.first * n / 48000.0 + 0.4 * t.first + seed);
            lp += 0.06 * (g(rng) - lp);
            x = (float)(v + noise * 4 * lp + 3e-4 * g(rng));
            n++;
        }
        hk_capture(buf.data(), 512, 1);
        hk_get_status(&st);
    } while (st.find_state != HK_FIND_READY && n < 48000 * 5);
    hk_find_result r;
    hk_find_compute(&r);
    return r;
}

// The same case over many noise patterns: one lucky (or unlucky) noise draw proves nothing, and
// the C++ libraries on Linux and macOS draw different noise from the same seed.
static void scenario_find(const char* title, std::vector<std::pair<double, double>> tones, double noise, double expect_f0,
                          double tol) {
    std::printf("\n== %s\n", title);
    const int runs = 40;
    int good = 0;
    double worst = 0;
    hk_find_result bad{};
    bool have_bad = false;
    for (int i = 0; i < runs; i++) {
        hk_find_result r = find_once(tones, noise, 1000 + i);
        const bool ok = expect_f0 > 0 ? (r.ok && std::fabs(r.f0 - expect_f0) <= tol) : !r.ok;
        if (ok) {
            good++;
            if (r.ok) worst = std::max(worst, std::fabs(r.f0 - expect_f0));
        } else if (!have_bad) {
            bad = r;
            have_bad = true;
        }
    }
    if (have_bad) std::printf("  e.g. a miss: ok=%d f0=%.4f\n", bad.ok, bad.f0);
    char msg[200];
    if (expect_f0 > 0)
        std::snprintf(msg, sizeof msg, "%d/%d noise patterns found %.3f Hz (+- %.3f), worst error %.3f Hz", good, runs, expect_f0, tol, worst);
    else
        std::snprintf(msg, sizeof msg, "%d/%d noise patterns report nothing found", good, runs);
    check(good == runs, msg);
}

static void scenario_no_path() {
    std::printf("\n== ANC with the mic outside the cup (can't hear the headphones)\n");
    Config c;
    c.sec_gain = 0.0;
    World w(c);
    setup(w, HK_MODE_ANC, 60.0, 3);
    hk_set_armed(1);
    w.run(6.0);
    hk_status st;
    hk_get_status(&st);
    std::printf("  anc_state=%d error=%d\n", st.anc_state, st.anc_error);
    check(st.anc_state == HK_ANC_FAILED && st.anc_error == HK_ANC_ERR_NO_PATH, "fails with 'mic can't hear the headphones'");
    double db[K];
    w.reduction(1.0, db);
    check(std::fabs(db[0]) < 1.0, "and plays nothing afterwards");
}

static void run_isolated(std::function<void()> fn) {
    std::fflush(stdout);
    pid_t pid = fork();
    if (pid == 0) { fails = 0; fn(); std::fflush(stdout); _exit(fails); }
    int status = 0;
    waitpid(pid, &status, 0);
    fails += WIFEXITED(status) ? WEXITSTATUS(status) : 1;
}

int main() {
    run_isolated([] {
        Config c;
        scenario_anc("ANC: in-cup mic, same clock, mains wandering +-0.01 Hz", c, 8, 20, nullptr, 18);
    });
    run_isolated([] {
        Config c;
        c.drift_ppm = 50;
        c.seed = 2;
        scenario_anc("ANC: 50 ppm clock drift (USB mic), volume halved at 20 s, cups shift at 35 s", c, 8, 50,
                     [](World& w, double t) {
                         if (t >= 20 && t < 21.5) { w.c.sec_gain = 0.25; }
                         if (t >= 35 && t < 36.5) { w.extra_delay = 0.0015; w.c.sec_gain = 0.35; }
                     },
                     15);
    });
    run_isolated([] {
        Config c;
        c.mic_in_cup = false;
        scenario_lock("LOCK: room mic, tuned once by ear, held 60 s while the mains wanders", c, HK_MODE_LOCK, 60, 15, true);
    });
    run_isolated([] {
        Config c;
        c.mic_in_cup = false;
        scenario_lock("MANUAL: same tuning, no lock (shows why Lock exists)", c, HK_MODE_MANUAL, 60, 15, false);
    });
    // ---- Bluetooth: same headphones, 250 ms later
    run_isolated([] {
        Config c;
        c.mic_in_cup = false;
        c.sec_delay = 0.25;
        c.wander = 0.03;
        c.wander_period = 60;
        c.rep_out = 0.25;
        c.rep_in = 0.005;
        scenario_lock("LOCK over Bluetooth: 250 ms delay reported, mains wandering +-0.03 Hz", c, HK_MODE_LOCK, 60, 14, true);
    });
    run_isolated([] {
        Config c;
        c.mic_in_cup = false;
        c.sec_delay = 0.25;
        c.wander = 0.03;
        c.wander_period = 60;
        scenario_lock("LOCK over Bluetooth: same, delay not reported (no lead, like 1.0.2)", c, HK_MODE_LOCK, 60, 15, false);
    });
    run_isolated([] {
        Config c;
        c.mic_in_cup = false;
        c.sec_delay = 0.25;
        c.rep_out = 0.25;
        c.rep_in = 0.005;
        scenario_lock("LOCK over Bluetooth: delay steps 250 -> 290 ms at 30 s (codec change), reported", c, HK_MODE_LOCK, 60, 15, true,
                      [](World& w, double t) {
                          if (t >= 30 && w.c.sec_delay < 0.27) { w.c.sec_delay = 0.29; hk_set_latency(0.29, 0.005); }
                      });
    });
    run_isolated([] {
        Config c;
        c.sec_delay = 0.25;
        scenario_anc("ANC over Bluetooth: in-cup mic, 250 ms delay, nothing reported (measured)", c, 8, 30, nullptr, 14);
    });
    run_isolated([] {
        Config c;
        c.sec_delay = 0.25;
        c.rep_out = 0.15;   // the platform underestimates it
        c.rep_in = 0.005;
        c.drift_ppm = 20;
        c.bt_wander_ms = 0.4;
        c.seed = 3;
        scenario_anc("ANC over Bluetooth: headset clock 20 ppm off, delay wobbling +-0.4 ms, reported 100 ms short", c, 8, 40,
                     nullptr, 11);
    });
    run_isolated([] {
        Config c;
        c.sec_delay = 0.25;
        c.drift_ppm = 40;
        c.resync_ms = 3;   // a re-sync every 75 s; the first one lands at 75 s
        c.seed = 4;
        scenario_anc("ANC over Bluetooth: headset clock 40 ppm off, buffer drops 3 ms at 75 s", c, 8, 90, nullptr, 15);
    });

    // ---- the hum stops and comes back
    run_isolated([] {
        Config c;
        c.mic_in_cup = false;
        scenario_hum_gap("LOCK: the hum stops for 12 s and comes back", c, HK_MODE_LOCK, 12, 25, 15);
    });
    run_isolated([] {
        Config c;
        scenario_hum_gap("ANC: the hum stops for 12 s and comes back", c, HK_MODE_ANC, 12, 25, 12);
    });
    run_isolated([] {
        Config c;
        c.sec_delay = 0.25;
        scenario_hum_gap("ANC over Bluetooth: the hum stops for 12 s and comes back", c, HK_MODE_ANC, 12, 25, 8);
    });

    run_isolated([] { scenario_auto_remeasure(); });

    // ---- more of the hum: six overtones
    run_isolated([] {
        Config c;
        const double amp[6] = {0.02, 0.012, 0.008, 0.006, 0.004, 0.003}, ph[6] = {0.3, 1.1, -0.7, 2.0, -2.4, 0.9};
        for (int k = 0; k < 6; k++) { c.hum_amp[k] = amp[k]; c.hum_ph[k] = ph[k]; }
        scenario_anc("ANC: hum with six overtones (60-360 Hz), all six cancelled", c, 8, 25, nullptr, 14, 6);
    });

    run_isolated([] { scenario_find("Finder: 60 Hz mains hum + harmonics", {{60.013, 0.02}, {120.026, 0.012}, {180.039, 0.006}}, 0.005, 60.013, 0.06); });
    run_isolated([] { scenario_find("Finder: 120 Hz transformer hum, weak 60", {{60.0, 0.002}, {120.0, 0.02}, {240.0, 0.008}}, 0.005, 60.0, 0.06); });
    run_isolated([] { scenario_find("Finder: fan whine 237.4 Hz + 2nd harmonic", {{237.4, 0.01}, {474.8, 0.004}}, 0.005, 237.4, 0.08); });
    run_isolated([] { scenario_find("Finder: just noise", {}, 0.005, -1, 0); });
    run_isolated([] { scenario_no_path(); });

    std::printf("\n%s (%d failed)\n", fails ? "SOME CHECKS FAILED" : "ALL CHECKS PASSED", fails);
    return fails ? 1 : 0;
}
