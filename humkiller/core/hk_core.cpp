// HumKiller DSP core. Portable C++17, no platform headers.
//
// The output side plays up to four harmonics of a fundamental, each with its own complex weight
// (level + phase). The input side runs lock-in detectors at those same harmonics on the mic, and
// depending on the mode:
//   MANUAL  nothing listens back; the tones free-run at the frequency you set.
//   LOCK    a PLL keeps the tones locked to the hum the mic hears, so a level/phase you tune by ear
//           stays tuned while the mains frequency wanders.
//   ANC     the mic sits inside the earcup. The secondary path (headphone driver -> mic) is measured
//           with probe tones, then a narrowband LMS drives the residual down. A small alternating
//           wobble on the weights keeps re-measuring the path so it follows volume changes, the cups
//           shifting and clock drift between the mic and the headphones.
//
// Everything works on per-segment phasors, not per-sample filters, so the few milliseconds of
// CoreAudio latency only shift a phase the adaptation absorbs. That is what makes tonal ANC
// possible off-device, and also why broadband ANC isn't.
//
// Bluetooth adds 150-300 ms instead of a few, which changes two things:
//   - ANC has to wait that long after every weight change before the mic segment means anything.
//     Calibration measures the real delay (a probe step, timed in short blocks) instead of
//     assuming one, and every later segment waits for it.
//   - A tone made now is heard a delay later, by when the hum has moved on f * delay cycles. If
//     the hum's frequency wanders, that offset wanders with it. The platform's reported latency
//     (hk_set_latency) is turned into a phase lead of f * delay, so the alignment no longer
//     depends on f, and a reported change in the delay is followed without retuning.

#include "hk_core.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <complex>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <vector>

namespace {

using cpx = std::complex<double>;
constexpr int K = HK_MAX_HARMONICS;
constexpr double PI = 3.14159265358979323846;
constexpr double TAU = 2.0 * PI;

// Lock-in window: at least this long, rounded up to whole cycles of the fundamental.
constexpr double MIN_WINDOW_S = 0.08;
constexpr int    MIN_CYCLES = 5;          // >= 5 keeps the noise bins off the harmonics
constexpr int    NOISE_BIN_OFF = 3;       // noise is read 3 DFT bins either side of each harmonic
constexpr double ANC_SETTLE_S = 0.12;     // after a weight change: output buffer + smoothing + mic buffer (wired)
constexpr double SETTLE_MAX_S = 1.5;      // nothing real is slower than this; Bluetooth is 0.15-0.35
// Loop-delay scan (ANC calibration): the probe is switched on and the mic is read in short blocks
// until it hears it. Blocks are whole cycles of the fundamental, at least 20 ms.
constexpr double SCAN_BLOCK_S = 0.02;
constexpr double SCAN_MIN_S = 0.5;
constexpr double SCAN_MAX_S = 2.4;
constexpr int    SCAN_MAX_BLOCKS = 160;   // 2.4 s of >= 20 ms blocks, with room to spare
constexpr int    CAL_POST = 100;          // calibration step: the probe is off again after the scan
constexpr double SMOOTH_S = 0.008;        // output weight smoothing (no clicks)
constexpr double W_MAX = 0.1;             // per-harmonic output cap, -20 dBFS
constexpr double OUT_CLIP = 0.5;
constexpr double PROBE_START = 0.005;     // -46 dBFS, doubled until the mic hears it
constexpr double PROBE_STEP = 2.0;
constexpr double PROBE_MAX = 0.08;        // -22 dBFS, four doublings up
// PLL gains per segment: LOCK listens to the room (strong hum, short segments); ANC listens to a
// residual that's mostly cancelled, so it gets a narrower loop. Both settle in a couple of seconds,
// far faster than mains frequency actually moves.
constexpr double PLL_KP_LOCK = 0.2, PLL_KI_LOCK = 0.008;
constexpr double PLL_KP_ANC = 0.12, PLL_KI_ANC = 0.004;
constexpr double PLL_MAX_DF = 2.0;        // Hz either side of the frequency you set
constexpr double LOCK_SNR = 3.0;          // ~10 dB over the neighbouring noise
constexpr double ANC_MU_FAST = 0.25;      // while far from cancelled
constexpr double ANC_MU_SLOW = 0.08;      // once within 10 dB: less noise in the weights
constexpr double S_BETA = 0.03;
constexpr double SEG_REF_S = 0.2;         // the ANC segment the per-segment gains above were set for (wired)
constexpr int    REFIT_HOLDOFF = 8;       // segments after a re-fit in which more trouble means re-measure
// No tone without a hum to cancel (a pure tone in your ears is the "ringing").
constexpr double GATE_S = 0.1;            // Lock: tones fade in/out this fast
constexpr double GATE_DROP = 0.35;        // Lock: the hum fell to this fraction of what it was: it stopped
constexpr double GATE_UNLOCK_S = 1.5;     // Lock: or the PLL has lost it this long
constexpr double HOLD_DROP = 0.3;         // ANC: same idea, per harmonic
// ANC that barely cancels a tone for this long, once it has had time to settle in, re-measures by
// itself (at most once a minute); if that doesn't help either, the tone is left off.
constexpr double POOR_FRAC = 0.7;         // residual above -3 dB re. the hum with nothing playing
constexpr double POOR_S = 10.0;
constexpr double SETTLE_IN_S = 8.0;       // per SEG_REF_S of segment length
constexpr double AUTO_CAL_GAP_S = 60.0;
constexpr double WATCHDOG = 1.3;          // residual this far above the un-cancelled hum = diverging
constexpr double DITHER_FRAC = 0.05;      // wobble at -26 dB re. the un-cancelled hum
constexpr int    FIND_N = 1 << 16;
constexpr int    FIND_SCORE_H = 4;        // the finder picks the fundamental on its first 4 harmonics

double wrap_pi(double a) {
    a = std::fmod(a + PI, TAU);
    if (a < 0) a += TAU;
    return a - PI;
}
float to_db(double v) { return (float)(20.0 * std::log10(std::max(v, 1e-9))); }
double frac(double x) { return x - std::floor(x); }

// A complex weight as two floats in one 64-bit atomic, so the audio threads never see half an update.
struct AtomicCpx {
    std::atomic<uint64_t> bits{0};
    void store(cpx c) {
        float re = (float)c.real(), im = (float)c.imag();
        uint32_t a, b;
        std::memcpy(&a, &re, 4);
        std::memcpy(&b, &im, 4);
        bits.store((uint64_t)a | ((uint64_t)b << 32), std::memory_order_relaxed);
    }
    cpx load() const {
        uint64_t v = bits.load(std::memory_order_relaxed);
        uint32_t a = (uint32_t)v, b = (uint32_t)(v >> 32);
        float re, im;
        std::memcpy(&re, &a, 4);
        std::memcpy(&im, &b, 4);
        return {re, im};
    }
};

struct Shared {
    // UI -> audio
    std::atomic<int> mode{HK_MODE_LOCK};
    std::atomic<int> armed{0};
    std::atomic<double> f_user{60.0};
    std::atomic<uint32_t> f_gen{1};
    std::atomic<int> enabled[K];
    AtomicCpx w_user[K];
    std::atomic<float> master{1.0f};
    std::atomic<uint32_t> anc_gen{0};
    std::atomic<int> input_active{0};
    std::atomic<int> input_reset{1};
    std::atomic<double> fs_out{48000.0};
    std::atomic<double> fs_in{48000.0};
    std::atomic<int> find_state{HK_FIND_IDLE};
    std::atomic<uint32_t> find_gen{0};
    std::atomic<double> lat_out{0.0}, lat_in{0.0};   // platform-reported, seconds
    std::atomic<float> gate{0.0f};                   // Lock: 1 = the hum is there, play
    std::atomic<double> psi_kick{0.0};               // Lock: phase step for the output oscillator, cycles

    // input -> output
    std::atomic<double> f_live{60.0};
    AtomicCpx w_anc[K];

    // input -> UI. The audio thread only ever try_locks, so it never waits on the UI.
    std::mutex st_mu;
    hk_status st{};
    hk_harmonic_status hst[K]{};
};

Shared g;
std::vector<float> g_find_buf(FIND_N);

// ---------------------------------------------------------------------------------------------
// Output

struct OutState {
    double psi = 0;     // fundamental phase in cycles
    cpx w[K] = {};
    double gain = 0;
    double gate = 0;
};
OutState out_s;

// ---------------------------------------------------------------------------------------------
// Input

struct InState {
    double fs = 48000;
    double psi = 0;
    double f = 60, f_nom = 60;
    uint32_t f_gen_seen = 0, anc_gen_seen = 0, find_gen_seen = 0;
    int mode = -1;
    int en_seen[K] = {};

    // segment
    int pos = 0, settle = 0, win = 1;
    double t_seg0 = 0;       // input time at this segment's start, seconds
    cpx acc[K], acc_lo[K], acc_hi[K];
    cpx zlo[K], zhi[K], rlo[K], rhi[K];   // noise-bin oscillators and their per-sample turn
    double sumsq = 0;
    int nsq = 0;
    size_t find_pos = 0;

    // PLL
    bool acquired = false, locked = false;
    double phi_target = 0;
    double f_int = 0;        // integral path, Hz off f_nom
    double df_locked = 0;    // where the PLL sat (Hz off f_nom) the last time it was locked
    int good = 0, bad = 0;
    int pll_k = 0;

    // Lock: the tones only play while the hum is there
    bool gate_open = false;
    double lvl_ref = 0;
    int drop_n = 0, unlock_n = 0;
    double gate_closed_s = 1e9;   // how long the tones have been off

    // ANC
    int anc_state = HK_ANC_IDLE, anc_err = HK_ANC_ERR_NONE;
    int cal_step = 0;
    double probe = PROBE_START;
    bool active[K] = {};
    cpx W[K], Wapp[K], Wapp_prev[K], E_prev[K], S[K];
    cpx cal_e0[K], cal_sp[K];
    double cal_n0[K] = {};
    // loop delay: publish a weight -> render -> headphones -> mic -> this thread
    double settle_run = ANC_SETTLE_S;   // what every ANC segment waits for (measured delay + margin)
    double settle_extra = 0;            // one-off: let a probe die away before re-measuring the hum
    double loop_delay = -1;             // measured, seconds; -1 = not yet
    double scan_T = SCAN_MIN_S;
    bool scanning = false;
    int scan_n = 0, scan_len = 0;
    cpx scan_Z[SCAN_MAX_BLOCKS][K];
    cpx scan_pre[K], scan_post[K];      // the hum alone, just before and just after the scan
    double hum_lvl[K] = {};             // its level from all three readings (two before, one after)
    double t_pre = 0, t_post = 0, t_scan0 = 0;   // when those were read (window centres), seconds
    double D0[K] = {}, D0_cal[K] = {};
    int diverge[K] = {};
    int since_refit = 1 << 20;
    bool held[K] = {}, muted[K] = {};
    int hold_n[K] = {}, back_n[K] = {};
    double poor_t[K] = {};
    double t_run0 = 0, t_auto_cal = -1e9;
    bool auto_tried = false;   // re-measured by itself since you last started or changed something
    bool prev_valid = false;
    int parity = 0;
    double reduction[K] = {};

    // meters
    double mic[K] = {}, snr[K] = {};
    double f_disp = 60;
    double rms = 0;
};
InState in_s;

void publish_w(InState& s) {
    for (int k = 0; k < K; k++) g.w_anc[k].store(s.active[k] ? s.Wapp[k] : cpx(0));
}

int seg_len(double f, double fs) {
    const int cycles = std::max(MIN_CYCLES, (int)std::ceil(MIN_WINDOW_S * f));
    return std::max(16, (int)std::lround(cycles * fs / f));
}
int block_len(double f, double fs) {
    const int cycles = std::max(1, (int)std::ceil(SCAN_BLOCK_S * f));
    return std::max(16, (int)std::lround(cycles * fs / f));
}

void setup_segment(InState& s) {
    const double f = s.f;
    if (s.mode == HK_MODE_ANC && s.scanning) {
        s.win = block_len(f, s.fs);   // back to back from the moment the probe was published
        s.settle = 0;
    } else {
        s.win = seg_len(f, s.fs);
        s.settle = (s.mode == HK_MODE_ANC) ? (int)std::lround((s.settle_run + s.settle_extra) * s.fs) : 0;
        s.settle_extra = 0;
    }
    s.pos = 0;
    const double T = s.win / s.fs;
    for (int k = 0; k < K; k++) {
        s.acc[k] = s.acc_lo[k] = s.acc_hi[k] = 0;
        s.zlo[k] = s.zhi[k] = 1.0;
        s.rlo[k] = std::polar(1.0, -TAU * ((k + 1) * f - NOISE_BIN_OFF / T) / s.fs);
        s.rhi[k] = std::polar(1.0, -TAU * ((k + 1) * f + NOISE_BIN_OFF / T) / s.fs);
    }
    s.sumsq = 0;
    s.nsq = 0;
}

void anc_idle(InState& s) {
    s.anc_state = HK_ANC_IDLE;
    for (int k = 0; k < K; k++) {
        s.W[k] = s.Wapp[k] = 0;
        s.active[k] = false;
        s.reduction[k] = 0;
    }
    publish_w(s);
}

// The frequency the PLL held while everything was fine: callers record it, and go back to it when
// the hum stops (the PLL can chase the fading leftovers on the way down) and when re-measuring.
void pll_restore(InState& s) {
    s.f_int = s.df_locked;
    s.f = s.f_nom + s.df_locked;
}

double reported_latency() {
    return std::max(0.0, g.lat_out.load(std::memory_order_relaxed)) + std::max(0.0, g.lat_in.load(std::memory_order_relaxed));
}

// automatic: started by the watchdog or by poor cancelling, not by you.
void anc_start_cal(InState& s, bool automatic = false) {
    if (automatic) {
        s.auto_tried = true;
        s.t_auto_cal = s.t_seg0;
    } else {
        s.auto_tried = false;
        for (int k = 0; k < K; k++) s.muted[k] = false;
    }
    s.anc_state = HK_ANC_CALIBRATING;
    s.anc_err = HK_ANC_ERR_NONE;
    s.cal_step = 0;
    s.probe = PROBE_START;
    s.prev_valid = false;
    s.acquired = false;
    s.locked = false;
    s.scanning = false;
    s.since_refit = 1 << 20;
    // Measure at the frequency the PLL last held the hum at, not wherever it wandered off to while
    // things went wrong: the hum mustn't turn during calibration.
    pll_restore(s);
    // Until the scan has measured the delay, go by what the platform says (if anything). A delay
    // measured earlier on these same streams is kept: re-calibrating doesn't change the hardware.
    const double hint = reported_latency();
    if (s.loop_delay < 0) s.settle_run = std::clamp(1.3 * hint + 0.06, ANC_SETTLE_S, SETTLE_MAX_S);
    s.scan_T = std::clamp(std::max(SCAN_MIN_S, s.loop_delay < 0 ? 1.5 * hint + 0.5 : 2.0 * s.loop_delay + 0.4), SCAN_MIN_S, SCAN_MAX_S);
    // Whatever was playing (a re-calibration) has to die away before the hum is measured.
    s.settle_extra = s.loop_delay < 0 ? 0.0 : s.loop_delay;
    s.t_pre = 0;
    for (int k = 0; k < K; k++) {
        s.active[k] = g.enabled[k].load(std::memory_order_relaxed) != 0 && !s.muted[k];
        s.held[k] = false;
        s.hold_n[k] = s.back_n[k] = 0;
        s.poor_t[k] = 0;
        s.W[k] = s.Wapp[k] = 0;
        s.S[k] = 0;
        s.cal_e0[k] = s.cal_sp[k] = 0;
        s.cal_n0[k] = 0;
        s.hum_lvl[k] = 0;
        s.D0[k] = s.D0_cal[k] = 0;
        s.diverge[k] = 0;
        s.reduction[k] = 0;
    }
    publish_w(s);
}

void anc_fail(InState& s, int err) {
    anc_idle(s);
    s.anc_state = HK_ANC_FAILED;
    s.anc_err = err;
}

// Called at segment boundaries: picks up whatever the UI changed.
void sync_controls(InState& s) {
    s.fs = g.fs_in.load(std::memory_order_relaxed);
    const int mode = g.mode.load(std::memory_order_relaxed);
    const bool armed = g.armed.load(std::memory_order_relaxed) != 0;
    const uint32_t fg = g.f_gen.load(std::memory_order_acquire);
    const uint32_t ag = g.anc_gen.load(std::memory_order_relaxed);

    const bool retune = fg != s.f_gen_seen;
    if (retune) {
        s.f_gen_seen = fg;
        s.f_nom = g.f_user.load(std::memory_order_relaxed);
        s.f = s.f_disp = s.f_nom;
        s.acquired = false;
        s.locked = false;
        s.f_int = s.df_locked = 0;
    }
    if (mode != s.mode && mode == HK_MODE_LOCK) {
        s.acquired = false;
        s.locked = false;
        s.f_int = 0;
        s.gate_open = false;
    }
    s.mode = mode;
    if (mode == HK_MODE_MANUAL) {
        s.f = s.f_nom;
        s.locked = false;
    }

    bool en_changed = false;
    for (int k = 0; k < K; k++) {
        int e = g.enabled[k].load(std::memory_order_relaxed);
        if (e != s.en_seen[k]) en_changed = true;
        s.en_seen[k] = e;
    }

    const bool want_anc = mode == HK_MODE_ANC && armed;
    if (!want_anc) {
        if (s.anc_state != HK_ANC_IDLE) anc_idle(s);
        s.anc_err = HK_ANC_ERR_NONE;
    } else if (s.anc_state == HK_ANC_IDLE || ag != s.anc_gen_seen || retune || en_changed) {
        anc_start_cal(s);
    }
    s.anc_gen_seen = ag;
    g.f_live.store(s.f, std::memory_order_relaxed);
}

// Type-2 PLL. P is the measured phasor at harmonic m (1-based); a phase error there is m times
// the fundamental's. The target phase is kept across dropouts, so when the hum comes back the
// tones return to the same alignment and a by-ear tuning survives.
// ANC segments are as long as the loop delay makes them; gains per segment are scaled by gs
// (segment length / SEG_REF_S) so the loop responds as fast in seconds as it does wired.
void pll_update(InState& s, cpx P, double noise, int m, double gs = 1.0) {
    const double T = (s.settle + s.win) / s.fs;
    const bool anc = s.mode == HK_MODE_ANC;
    const double KP = anc ? PLL_KP_ANC * gs : PLL_KP_LOCK, KI = anc ? PLL_KI_ANC * gs * gs : PLL_KI_LOCK;
    if (std::abs(P) < LOCK_SNR * noise) {
        s.good = 0;
        if (++s.bad > 8) s.locked = false;
        s.f = s.f_nom + s.f_int;   // no proportional step left standing on a reading we couldn't hear
        return;
    }
    // One reading above the noise after a gap can be a fluke, and a step taken on a random phase
    // throws the frequency off for as long as the gap lasts. Wait for a second one in a row.
    const bool after_gap = s.bad > 0;
    s.bad = 0;
    if (after_gap) return;
    const double ph = std::arg(P);
    if (!s.acquired) {
        s.acquired = true;
        s.phi_target = ph;
        s.good = 0;
        return;
    }
    double e = wrap_pi(ph - s.phi_target);
    const double scale = 1.0 / (TAU * T * m);   // radians per segment at harmonic m -> Hz
    s.f_int = std::clamp(s.f_int + KI * e * scale, -PLL_MAX_DF, PLL_MAX_DF);
    // Lock with the tones off (the hum just came back after a gap): step both oscillators straight
    // onto the hum instead of slewing there over seconds. Stepping them together keeps your tuning,
    // and a step in a tone that isn't playing is a step nobody hears.
    if (!anc && !s.gate_open && s.gate_closed_s > 0.3 && std::fabs(e) > 0.02) {
        const double d = e / (TAU * m);
        s.psi += d;
        if (s.psi >= 1.0) s.psi -= 1.0;
        if (s.psi < 0.0) s.psi += 1.0;
        g.psi_kick.store(g.psi_kick.load(std::memory_order_relaxed) + d, std::memory_order_release);
        e = 0;
    }
    const double df = std::clamp(KP * e * scale + s.f_int, -PLL_MAX_DF, PLL_MAX_DF);
    s.f = s.f_nom + df;
    s.good = std::fabs(e) < 0.35 ? s.good + 1 : 0;
    s.locked = s.good >= 5;
}


double cal_weight(int step, double p) {
    if (step <= 2) return 0;
    return (step % 2) ? p : -p;
}

// Loop-delay scan. +p is switched on and the mic read in short blocks: when does it hear it? Each
// block's response is projected onto the final one, x = 0 before the probe arrives and 1 after; a
// block it arrives partway through reads 1 - (how far in), so the arrival time comes out to a
// fraction of a block. Harmonics are combined, each weighted by how loud its probe is.
// The baseline (the hum alone) is read before the scan and again right after it with the probe
// off, and drawn as a straight line between the two: if the hum is a little off the set frequency
// it turns during the scan, and that turning must not pass for the probe arriving.
struct ScanFit {
    bool weak = true;
    int onset = -1;
    double delay = 0;
};

// What the mic would have heard in scan block j without the probe.
cpx scan_base(const InState& s, int j, int k, bool interp) {
    if (!interp) return s.scan_pre[k];
    const double B = block_len(s.f, s.fs) / s.fs;
    const double a = (s.t_scan0 + (j + 0.5) * B - s.t_pre) / std::max(1e-6, s.t_post - s.t_pre);
    return s.scan_pre[k] + (s.scan_post[k] - s.scan_pre[k]) * a;
}

double scan_noise_scale(const InState& s) { return std::sqrt((double)seg_len(s.f, s.fs) / block_len(s.f, s.fs)); }

ScanFit scan_fit(const InState& s, bool interp) {
    ScanFit r;
    const int nb = std::min(s.scan_len, SCAN_MAX_BLOCKS);
    const double B = block_len(s.f, s.fs) / s.fs;
    const double noise_scale = scan_noise_scale(s);
    const int q = std::max(4, nb / 4);   // blocks the final level is read from
    auto base = [&](int j, int k) { return scan_base(s, j, k, interp); };
    cpx dZ[K];
    double den = 0, snr2 = 0;
    for (int k = 0; k < K; k++) {
        dZ[k] = 0;
        if (!s.active[k]) continue;
        for (int j = nb - q; j < nb; j++) dZ[k] += s.scan_Z[j][k] - base(j, k);
        dZ[k] /= (double)q;
        den += std::norm(dZ[k]);
        snr2 += std::norm(dZ[k]) / std::max(1e-24, std::pow(s.cal_n0[k] * noise_scale, 2));
    }
    r.weak = !(den > 0 && snr2 >= 9.0);   // the probe has to be 3x the noise in one block
    if (r.weak) return r;
    auto x = [&](int j) {
        if (j < 0) return 0.0;
        double v = 0;
        for (int k = 0; k < K; k++)
            if (s.active[k]) v += ((s.scan_Z[j][k] - base(j, k)) * std::conj(dZ[k])).real();
        return std::clamp(v / den, 0.0, 1.0);
    };
    for (int j = 0; j + 2 < nb - q && r.onset < 0; j++)
        if (x(j) >= 0.5 && x(j + 1) >= 0.5 && x(j + 2) >= 0.5) r.onset = j;
    if (r.onset >= 0) r.delay = (r.onset + 1.0 - x(r.onset) - x(r.onset - 1)) * B;
    return r;
}

double seg_center(const InState& s) { return s.t_seg0 + (s.settle + 0.5 * s.win) / s.fs; }

void begin_scan(InState& s) {
    s.scanning = true;
    s.scan_n = 0;
    s.scan_len = std::min(SCAN_MAX_BLOCKS, (int)std::ceil(s.scan_T * s.fs / block_len(s.f, s.fs)));
    s.t_scan0 = s.t_seg0 + (double)(s.settle + s.win) / s.fs;   // the next segment is the first block
    for (int k = 0; k < K; k++) s.Wapp[k] = s.active[k] ? cpx(s.probe) : cpx(0);
    publish_w(s);
}

void anc_scan(InState& s, const cpx* Z) {
    if (s.scan_n < SCAN_MAX_BLOCKS)
        for (int k = 0; k < K; k++) s.scan_Z[s.scan_n][k] = Z[k];
    if (++s.scan_n < s.scan_len) return;
    // Probe off, and read the hum once more. A first guess at the delay says how long it takes to
    // die away; if it wasn't heard at all there's nothing to wait for; otherwise wait as long as the scan was.
    const ScanFit pre = scan_fit(s, false);
    const double settle_post = pre.onset >= 0 ? std::clamp(1.3 * pre.delay + 0.08, ANC_SETTLE_S, s.scan_T)
                             : pre.weak      ? s.settle_run
                                             : s.scan_T;
    s.scanning = false;
    s.cal_step = CAL_POST;
    s.settle_extra = std::max(0.0, settle_post - s.settle_run);
    for (int k = 0; k < K; k++) s.Wapp[k] = 0;
    publish_w(s);
}

// Noise next to harmonic k for yes/no decisions: one segment's reading is itself noisy, so lean on
// the two read before the scan as well.
double cal_noise(const InState& s, const double* N, int k) {
    return s.cal_n0[k] > 0 ? (2.0 * s.cal_n0[k] + N[k]) / 3.0 : N[k];
}

// First weights from the hum (cal_e0) and the path (S), and start cancelling.
void anc_go(InState& s, const double* N) {
    bool any = false, any_hum = false;
    for (int k = 0; k < K; k++) {
        if (!s.active[k]) continue;
        const double d0 = s.hum_lvl[k] > 0 ? s.hum_lvl[k] : std::abs(s.cal_e0[k]);
        if (d0 < 3.0 * cal_noise(s, N, k)) { s.active[k] = false; continue; }   // nothing to cancel here
        any_hum = true;
        if (s.S[k] == cpx(0)) { s.active[k] = false; continue; }   // never heard the probe
        any = true;
        cpx w = -s.cal_e0[k] / s.S[k];
        if (std::abs(w) > W_MAX) w *= W_MAX / std::abs(w);
        s.W[k] = s.Wapp[k] = w;
        s.D0[k] = s.D0_cal[k] = d0;
    }
    if (!any_hum) { anc_fail(s, HK_ANC_ERR_NO_HUM); return; }
    if (!any) { anc_fail(s, HK_ANC_ERR_NO_PATH); return; }
    s.anc_state = HK_ANC_RUNNING;
    s.prev_valid = false;
    s.parity = 0;
    s.t_run0 = s.t_seg0;
    publish_w(s);
}

void anc_post(InState& s, const cpx* Z, const double* N) {
    for (int k = 0; k < K; k++) s.scan_post[k] = Z[k];
    s.t_post = seg_center(s);
    const ScanFit fit = scan_fit(s, true);
    if (fit.onset < 0) {
        // Too quiet to time: louder. Clearly heard but no clean step before the end: longer.
        if (fit.weak ? s.probe >= PROBE_MAX : s.scan_T >= SCAN_MAX_S) { anc_fail(s, HK_ANC_ERR_NO_PATH); return; }
        if (fit.weak) s.probe = std::min(PROBE_MAX, s.probe * PROBE_STEP);
        else s.scan_T = std::min(SCAN_MAX_S, s.scan_T * 1.6);
        for (int k = 0; k < K; k++) s.scan_pre[k] = Z[k];   // the probe is off: this is the new baseline
        s.t_pre = s.t_post;
        begin_scan(s);
        return;
    }
    s.loop_delay = fit.delay;
    s.settle_run = std::clamp(1.15 * s.loop_delay + 0.05, ANC_SETTLE_S, SETTLE_MAX_S);
    for (int k = 0; k < K; k++) {
        s.hum_lvl[k] = (2.0 * std::abs(s.scan_pre[k]) + std::abs(Z[k])) / 3.0;
        s.cal_e0[k] = Z[k];   // the freshest reading of the hum, for the first weights' phase
    }

    // The scan already heard the probe for a while once it arrived: if that reads the path clearly
    // for every tone, that's the path, and the +-p steps (more beeping) can be skipped.
    const int nb = std::min(s.scan_len, SCAN_MAX_BLOCKS);
    const double B = block_len(s.f, s.fs) / s.fs;
    const int j0 = std::min(nb, (int)std::ceil((s.loop_delay + 3.0 * SMOOTH_S) / B) + 1);
    const int cnt = nb - j0;
    bool clear = cnt >= 4;
    cpx Sk[K];
    for (int k = 0; k < K && clear; k++) {
        Sk[k] = 0;
        if (!s.active[k] || s.hum_lvl[k] < 3.0 * cal_noise(s, N, k)) continue;   // no hum here: anc_go drops it
        cpx m = 0;
        for (int j = j0; j < nb; j++) m += s.scan_Z[j][k] - scan_base(s, j, k, true);
        m /= (double)cnt;
        if (std::abs(m) < 8.0 * s.cal_n0[k] * scan_noise_scale(s) / std::sqrt((double)cnt)) clear = false;
        Sk[k] = m / s.probe;
    }
    if (clear) {
        for (int k = 0; k < K; k++) s.S[k] = s.active[k] ? Sk[k] : cpx(0);
        anc_go(s, N);
        return;
    }
    for (int k = 0; k < K; k++) s.Wapp[k] = s.active[k] ? cpx(s.probe) : cpx(0);
    s.cal_step = 3;
    publish_w(s);
}

// Segment schedule during calibration (W in effect during that segment):
//   0: 0 (whatever played before dies away, ignored)   1,2: 0 -> hum level and noise
//   scan: +p, short blocks   post: 0 -> hum again, loop delay   3,5: +p   4,6: -p -> path
void anc_cal(InState& s, const cpx* Z, const double* N) {
    const int st = s.cal_step;
    if (st == CAL_POST) { anc_post(s, Z, N); return; }
    for (int k = 0; k < K; k++) {
        if (!s.active[k]) continue;
        if (st == 1 || st == 2) { s.cal_e0[k] += Z[k] * 0.5; s.cal_n0[k] += N[k] * 0.5; }
        if (st >= 3) s.cal_sp[k] += ((st % 2) ? Z[k] : -Z[k]);
    }
    if (st == 1 || st == 2) s.t_pre += 0.5 * seg_center(s);
    if (st == 2) {
        for (int k = 0; k < K; k++) s.scan_pre[k] = s.cal_e0[k];
        begin_scan(s);
        return;
    }
    if (st < 6) {
        s.cal_step++;
        for (int k = 0; k < K; k++) s.Wapp[k] = cal_weight(s.cal_step, s.probe);
        publish_w(s);
        return;
    }

    bool weak = false;
    for (int k = 0; k < K; k++) {
        if (!s.active[k]) continue;
        const cpx Sk = s.cal_sp[k] / (4.0 * s.probe);
        if (s.hum_lvl[k] < 3.0 * cal_noise(s, N, k)) continue;   // nothing to cancel here: anc_go drops it
        if (std::abs(Sk) * s.probe < 4.0 * N[k]) { weak = true; s.S[k] = 0; continue; }
        s.S[k] = Sk;
    }
    if (weak && s.probe < PROBE_MAX) {
        s.probe = std::min(PROBE_MAX, s.probe * PROBE_STEP);
        for (int k = 0; k < K; k++) s.cal_sp[k] = 0;
        s.cal_step = 3;
        for (int k = 0; k < K; k++) s.Wapp[k] = s.active[k] ? cpx(s.probe) : cpx(0);
        publish_w(s);
        return;
    }
    anc_go(s, N);
}

// A change in the delay alone (a Bluetooth headset re-syncing its buffer, the cups shifting) turns
// every harmonic's path at once. The path can then be read straight off the last two segments:
// whatever changed in what we played (dW: the wobble, and the LMS stepping the wrong way) shows up
// at the mic as S * dW, whatever the hum is doing. Both segments have to be from after the change,
// which is why this waits for a third bad segment. If it doesn't hold, re-measure.
bool anc_refit(InState& s, const cpx* Z, const double* N) {
    if (!s.prev_valid) return false;
    cpx Snew[K];
    bool any = false;
    for (int k = 0; k < K; k++) {
        if (!s.active[k] || s.held[k]) continue;
        Snew[k] = s.S[k];
        const cpx dW = s.Wapp[k] - s.Wapp_prev[k];
        if (std::abs(dW * s.S[k]) < 6.0 * N[k]) {   // too little change to read the path from
            if (s.diverge[k]) return false;
            continue;
        }
        Snew[k] = (Z[k] - s.E_prev[k]) / dW;
        const double ratio = std::abs(Snew[k]) / std::max(std::abs(s.S[k]), 1e-12);
        if (ratio < 0.33 || ratio > 3.0) return false;   // not just a turn: something else changed
        any = true;
    }
    if (!any) return false;
    for (int k = 0; k < K; k++) {
        if (!s.active[k] || s.held[k]) continue;
        cpx w = s.Wapp[k] - Z[k] / Snew[k];   // -(the hum, as the new path says it is) / path
        if (std::abs(w) > W_MAX) w *= W_MAX / std::abs(w);
        s.S[k] = Snew[k];
        s.W[k] = s.Wapp[k] = w;
        s.diverge[k] = 0;
    }
    s.prev_valid = false;
    s.since_refit = 0;
    publish_w(s);
    return true;
}

void anc_run(InState& s, const cpx* Z, const double* N) {
    int pll_k = -1;   // the PLL follows the lowest active harmonic, always the same one
    cpx pll_P;
    for (int k = 0; k < K && pll_k < 0; k++) if (s.active[k]) pll_k = k;
    if (pll_k >= 0 && pll_k != s.pll_k) { s.pll_k = pll_k; s.acquired = false; s.f_int = 0; }

    // Per-segment steps, scaled so that long (Bluetooth) segments adapt as fast in seconds.
    const double Tseg = (s.settle + s.win) / s.fs;
    const double gs = std::clamp(Tseg / SEG_REF_S, 1.0, 3.0);
    const double beta = std::min(0.09, S_BETA * gs), s_lim = std::min(0.3, 0.2 * gs);
    const double mu_fast = std::min(0.5, ANC_MU_FAST * gs), mu_slow = std::min(0.25, ANC_MU_SLOW * gs);
    const double d_a = std::min(0.1, 0.03 * gs);
    const bool settled_in = s.t_seg0 - s.t_run0 > SETTLE_IN_S * gs;

    // Watchdog against the level measured at calibration: if we're making it louder (the cups
    // moved a lot, the path flipped past 90 degrees, the Bluetooth delay jumped), first try a
    // re-fit, then re-measure. A genuinely louder hum trips it too, which is fine.
    s.since_refit++;
    int worst = 0;
    for (int k = 0; k < K; k++) {
        if (!s.active[k] || s.held[k]) continue;
        if (std::abs(Z[k]) > WATCHDOG * s.D0_cal[k] && s.D0_cal[k] > 3.0 * N[k]) worst = std::max(worst, ++s.diverge[k]);
        else s.diverge[k] = 0;
    }
    const bool may_refit = s.since_refit > REFIT_HOLDOFF;
    if (worst >= 3 || (worst == 2 && !may_refit)) {
        if (may_refit && anc_refit(s, Z, N)) return;
        anc_start_cal(s, true);
        return;
    }

    bool dropping = false;   // a harmonic's hum is fading: don't let the PLL chase what's left
    for (int k = 0; k < K; k++) {
        if (!s.active[k]) continue;
        const cpx E = Z[k];
        cpx& S = s.S[k];
        if (s.held[k]) {
            // Tone off, so E is the hum alone. Once it's clearly back for a few segments, cancel it
            // straight away with the path we already know: no re-measuring after a fridge cycle.
            s.back_n[k] = std::abs(E) > 4.0 * N[k] ? s.back_n[k] + 1 : 0;
            if (s.back_n[k] >= 3) {
                s.held[k] = false;
                s.back_n[k] = s.hold_n[k] = 0;
                s.poor_t[k] = 0;
                s.D0[k] = s.D0_cal[k] = std::abs(E);
                cpx w = -E / S;
                if (std::abs(w) > W_MAX) w *= W_MAX / std::abs(w);
                s.W[k] = s.Wapp[k] = w;
                s.E_prev[k] = E;      // a valid pair for path tracking: E was heard with nothing playing
                s.Wapp_prev[k] = 0;
                // The PLL drifted a little while the hum was gone; there's no by-ear tuning to keep
                // in ANC, so let it lock on where the hum is now instead of pulling the phase back.
                if (k == pll_k) s.acquired = false;
            }
            if (k == pll_k) pll_P = E;
            continue;
        }
        // The hum stopped (a fridge cycling off): without our share, what's left is far below what
        // it was. Tone off, rather than ring in your ears with nothing to cancel. On the way down
        // nothing is learned: the mic changing that much while we barely changed what we play
        // would read as the path changing, and the path is what cancelling needs when it's back.
        if (std::abs(E - S * s.Wapp[k]) < HOLD_DROP * s.D0[k] && s.D0[k] > 3.0 * N[k]) {
            dropping = true;
            s.E_prev[k] = E;
            s.Wapp_prev[k] = s.Wapp[k];
            if (++s.hold_n[k] >= 2) {
                s.held[k] = true;
                s.hold_n[k] = s.back_n[k] = 0;
                s.W[k] = s.Wapp[k] = 0;
                s.reduction[k] = 0;
                s.poor_t[k] = 0;
                if (k == pll_k) pll_restore(s);
            }
            continue;
        }
        s.hold_n[k] = 0;

        if (s.prev_valid) {
            // Path tracking: any change in what we played (the wobble, or an LMS step) shows up
            // as a change in what the mic hears, S times that change.
            const cpx dW = s.Wapp[k] - s.Wapp_prev[k];
            const cpx dE = E - s.E_prev[k];
            if (std::abs(S * dW) > N[k]) {
                cpx step = beta * (dE - S * dW) * std::conj(dW) / std::norm(dW);
                const double lim = s_lim * std::abs(S);
                if (std::abs(step) > lim) step *= lim / std::abs(step);
                S += step;
            }
        }
        s.E_prev[k] = E;
        s.Wapp_prev[k] = s.Wapp[k];

        const cpx E0 = E - S * (s.Wapp[k] - s.W[k]);   // residual without the wobble
        const cpx Dhat = E - S * s.Wapp[k];             // the hum as it would be without us
        if (k == pll_k) pll_P = Dhat;
        s.D0[k] = (1.0 - d_a) * s.D0[k] + d_a * std::abs(Dhat);

        const double mu = std::abs(E0) > 0.3 * s.D0[k] ? mu_fast : mu_slow;
        s.W[k] -= mu * E0 / S;
        if (std::abs(s.W[k]) > W_MAX) s.W[k] *= W_MAX / std::abs(s.W[k]);
        s.reduction[k] = 20.0 * std::log10(std::max(std::abs(E0), 1e-12) / std::max(s.D0[k], 1e-12));
        // Judged against the hum as last measured with nothing playing (calibration, or coming back
        // after a gap), not against D0: D0 comes through S, and a wrong S can make a useless tone
        // look like it's working.
        s.poor_t[k] = (settled_in && std::abs(E0) > POOR_FRAC * s.D0_cal[k]) ? s.poor_t[k] + Tseg : 0.0;

        double d = DITHER_FRAC * s.D0[k] / std::max(std::abs(S), 1e-9);
        d = std::min(d, 0.2 * W_MAX);
        s.Wapp[k] = s.W[k] + (s.parity ? d : -d);
    }
    s.prev_valid = true;
    s.parity ^= 1;

    // A tone that's barely cancelling: re-measure, once (and not more than once a minute). If it's
    // still no good after that, the mic can't hear what your ear does at that frequency (it's too
    // far from the ear canal), and the tone is left off instead of playing uselessly.
    for (int k = 0; k < K; k++) {
        if (!s.active[k] || s.held[k] || s.poor_t[k] < POOR_S) continue;
        if (!s.auto_tried && s.t_seg0 - s.t_auto_cal > AUTO_CAL_GAP_S) { anc_start_cal(s, true); return; }
        s.muted[k] = true;
        s.active[k] = false;
        s.W[k] = s.Wapp[k] = 0;
        s.poor_t[k] = 0;
    }
    // Not while any harmonic is going wrong: a path change turns them all, Dhat is only the hum when
    // S is right, and chasing a bad Dhat would turn the hum under the re-fit or re-measure that
    // follows.
    // Nor while its tone is on hold: the hum's phase against the PLL drifts while it's away, and
    // pulling it back would swing the frequency just as cancelling resumes; it re-latches instead.
    if (pll_k >= 0 && worst == 0 && !dropping && !s.held[pll_k]) {
        pll_update(s, pll_P, N[pll_k], pll_k + 1, gs);
        if (s.locked && !s.held[pll_k]) s.df_locked = s.f_int;
    }
    publish_w(s);
}

// Lock: play only while the hum is there. Opens once the PLL has locked; closes when the hum's level
// drops (it stopped: what the mic still hears is our own tones leaking back, which would otherwise
// keep the PLL locked on itself and the tones ringing) or the PLL has lost it for a while.
void lock_gate(InState& s, cpx P, double noise) {
    const double lvl = std::abs(P);
    const double T = (s.settle + s.win) / s.fs;
    if (s.gate_open) {
        s.drop_n = lvl < GATE_DROP * s.lvl_ref ? s.drop_n + 1 : 0;
        s.unlock_n = s.locked ? 0 : s.unlock_n + 1;
        if (s.drop_n >= 3 || s.unlock_n * T > GATE_UNLOCK_S) {
            s.gate_open = false;
            s.drop_n = s.unlock_n = 0;
            s.gate_closed_s = 0;
        } else {
            s.lvl_ref += 0.03 * (lvl - s.lvl_ref);   // follows slow changes in the hum (~3 s)
        }
    } else if (s.locked && s.good >= 5 && lvl > LOCK_SNR * noise) {   // five fresh readings: not a fluke
        s.gate_open = true;
        s.lvl_ref = lvl;
        s.drop_n = s.unlock_n = 0;
    } else {
        s.gate_closed_s += T;
    }
    g.gate.store(s.gate_open ? 1.0f : 0.0f, std::memory_order_relaxed);
}

void publish_status(InState& s) {
    std::unique_lock<std::mutex> lk(g.st_mu, std::try_to_lock);
    if (!lk.owns_lock()) return;
    g.st.locked = s.locked;
    g.st.freq = s.f_disp;
    g.st.anc_state = s.anc_state;
    g.st.anc_error = s.anc_err;
    g.st.input_rms_db = to_db(s.rms);
    g.st.loop_delay_ms = s.loop_delay < 0 ? -1.0f : (float)(s.loop_delay * 1000.0);
    bool playing = false;
    for (int k = 0; k < K; k++) playing |= s.active[k] && !s.held[k];
    if (s.mode == HK_MODE_LOCK) {
        g.st.tones_on = s.gate_open;
        g.st.hum_present = s.gate_open || s.locked;
    } else if (s.mode == HK_MODE_ANC) {
        const bool cal = s.anc_state == HK_ANC_CALIBRATING, run = s.anc_state == HK_ANC_RUNNING;
        g.st.tones_on = cal || (run && playing);
        g.st.hum_present = cal || (run && playing) || (s.anc_state == HK_ANC_FAILED && s.anc_err != HK_ANC_ERR_NO_HUM);
    } else {
        g.st.tones_on = 1;
        g.st.hum_present = 1;
    }
    for (int k = 0; k < K; k++) {
        g.hst[k].mic_db = to_db(s.mic[k]);
        g.hst[k].snr_db = to_db(s.snr[k]);
        g.hst[k].reduction_db = (float)s.reduction[k];
        g.hst[k].anc_active = s.anc_state == HK_ANC_RUNNING && s.active[k] && !s.held[k];
        g.hst[k].held = s.anc_state == HK_ANC_RUNNING && s.active[k] && s.held[k];
        g.hst[k].muted = s.muted[k];
    }
}

void end_segment(InState& s) {
    const double nrm = 2.0 / s.win;
    cpx Z[K];
    double N[K];
    for (int k = 0; k < K; k++) {
        Z[k] = s.acc[k] * nrm;
        N[k] = std::sqrt(0.5 * (std::norm(s.acc_lo[k]) + std::norm(s.acc_hi[k]))) * nrm;
        s.mic[k] = std::abs(Z[k]);
        s.snr[k] = s.mic[k] / std::max(N[k], 1e-12);
    }
    s.rms = s.nsq ? std::sqrt(s.sumsq / s.nsq) : 0;
    s.f_disp += 0.15 * (s.f - s.f_disp);

    if (s.mode == HK_MODE_LOCK) {
        // Lock on the lowest harmonic you're cancelling: that's the alignment you tuned by ear.
        int m = 0;
        while (m < K - 1 && !s.en_seen[m]) m++;
        if (m != s.pll_k) { s.pll_k = m; s.acquired = false; s.f_int = 0; }
        pll_update(s, Z[m], N[m], m + 1);
        const bool was_open = s.gate_open;
        lock_gate(s, Z[m], N[m]);
        if (s.gate_open && s.locked && s.drop_n == 0) s.df_locked = s.f_int;
        if (was_open && !s.gate_open) pll_restore(s);
    } else if (s.mode == HK_MODE_ANC) {
        if (s.anc_state == HK_ANC_CALIBRATING) {
            if (s.scanning) anc_scan(s, Z);
            else anc_cal(s, Z, N);
        } else if (s.anc_state == HK_ANC_RUNNING) {
            anc_run(s, Z, N);
        }
    }
    publish_status(s);
    sync_controls(s);
    s.t_seg0 += (double)(s.settle + s.win) / s.fs;
    setup_segment(s);
}

void reset_input(InState& s) {
    const int mode = s.mode;
    s = InState{};
    s.mode = mode;
    s.f_gen_seen = 0;   // forces a retune pickup
    s.anc_gen_seen = g.anc_gen.load(std::memory_order_relaxed);
    sync_controls(s);
    setup_segment(s);
}

// ---------------------------------------------------------------------------------------------
// Hum finder

void fft(std::vector<cpx>& a) {
    const size_t n = a.size();
    for (size_t i = 1, j = 0; i < n; i++) {
        size_t bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) std::swap(a[i], a[j]);
    }
    for (size_t len = 2; len <= n; len <<= 1) {
        const cpx wl = std::polar(1.0, -TAU / (double)len);
        for (size_t i = 0; i < n; i += len) {
            cpx w = 1;
            for (size_t j = 0; j < len / 2; j++) {
                cpx u = a[i + j], v = a[i + j + len / 2] * w;
                a[i + j] = u + v;
                a[i + j + len / 2] = u - v;
                w *= wl;
            }
        }
    }
}

}  // namespace

// ---------------------------------------------------------------------------------------------
// C API

extern "C" {

void hk_init(void) {
    for (int k = 0; k < K; k++) {
        g.enabled[k].store(k == 0, std::memory_order_relaxed);
        g.w_user[k].store(std::polar(std::pow(10.0, -50.0 / 20.0), 0.0));
        g.w_anc[k].store(0);
    }
    g.f_user.store(60.0);
    g.f_live.store(60.0);
    g.f_gen.fetch_add(1);
    g.input_reset.store(1);
}

void hk_set_output_rate(double hz) { if (hz > 0) g.fs_out.store(hz); }
void hk_set_input_rate(double hz) { if (hz > 0) g.fs_in.store(hz); }

void hk_set_latency(double output_s, double input_s) {
    g.lat_out.store(std::isfinite(output_s) ? std::clamp(output_s, 0.0, 2.0) : 0.0, std::memory_order_relaxed);
    g.lat_in.store(std::isfinite(input_s) ? std::clamp(input_s, 0.0, 2.0) : 0.0, std::memory_order_relaxed);
}

void hk_set_input_active(int active) {
    if (active) g.input_reset.store(1, std::memory_order_release);
    else for (int k = 0; k < K; k++) g.w_anc[k].store(0);
    g.input_active.store(active ? 1 : 0, std::memory_order_release);
}

void hk_render(float* out, int frames, int channels) {
    OutState& s = out_s;
    const double fs = g.fs_out.load(std::memory_order_relaxed);
    const int mode = g.mode.load(std::memory_order_relaxed);
    const bool live = mode != HK_MODE_MANUAL && g.input_active.load(std::memory_order_relaxed);
    const double f = live ? g.f_live.load(std::memory_order_relaxed) : g.f_user.load(std::memory_order_relaxed);
    const bool armed = g.armed.load(std::memory_order_relaxed) != 0;

    cpx tgt[K];
    for (int k = 0; k < K; k++) {
        const bool en = g.enabled[k].load(std::memory_order_relaxed) != 0;
        tgt[k] = !en ? cpx(0) : (mode == HK_MODE_ANC ? g.w_anc[k].load() : g.w_user[k].load());
    }
    // Heard a delay from now, when the hum is f * delay cycles further on: start the tones that far
    // ahead. Applied as a rotation of each weight, so a change glides through the same smoothing as
    // any other weight change instead of sweeping the phase.
    if (live) {
        const double lead = f * (std::max(0.0, g.lat_out.load(std::memory_order_relaxed)) +
                                 std::max(0.0, g.lat_in.load(std::memory_order_relaxed)));
        if (lead > 0)
            for (int k = 0; k < K; k++) tgt[k] *= std::polar(1.0, TAU * frac((k + 1) * lead));
    }
    const double gt = armed ? (mode == HK_MODE_ANC ? 1.0 : (double)g.master.load(std::memory_order_relaxed)) : 0.0;
    // Lock with a mic: nothing plays until the hum is there and locked, and it fades out when the hum stops.
    const double gate_t = (live && mode == HK_MODE_LOCK) ? (double)g.gate.load(std::memory_order_relaxed) : 1.0;
    const double a = 1.0 - std::exp(-1.0 / (SMOOTH_S * fs));
    const double ag = 1.0 - std::exp(-1.0 / (GATE_S * fs));
    const double inc = f / fs;
    const double kick = g.psi_kick.exchange(0.0, std::memory_order_acquire);
    if (kick != 0.0) s.psi = frac(s.psi + kick);

    for (int i = 0; i < frames; i++) {
        s.gain += a * (gt - s.gain);
        s.gate += ag * (gate_t - s.gate);
        double y = 0;
        // One exact phasor per sample; harmonic k is its (k+1)th power.
        const cpx z1 = std::polar(1.0, TAU * s.psi);
        cpx z = z1;
        for (int k = 0; k < K; k++) {
            s.w[k] += a * (tgt[k] - s.w[k]);
            y += (s.w[k] * z).real();
            z *= z1;
        }
        y = std::clamp(y * s.gain * s.gate, -OUT_CLIP, OUT_CLIP);
        for (int c = 0; c < channels; c++) out[i * channels + c] = (float)y;
        s.psi += inc;
        if (s.psi >= 1.0) s.psi -= 1.0;
    }
}

void hk_capture(const float* in, int frames, int channels) {
    InState& s = in_s;
    if (g.input_reset.exchange(0, std::memory_order_acquire)) reset_input(s);
    if (channels < 1) return;

    const bool finding = g.find_state.load(std::memory_order_relaxed) == HK_FIND_CAPTURING;
    if (finding) {
        const uint32_t fg = g.find_gen.load(std::memory_order_relaxed);
        if (fg != s.find_gen_seen) { s.find_gen_seen = fg; s.find_pos = 0; }
    }

    for (int i = 0; i < frames; i++) {
        double x = 0;
        for (int c = 0; c < channels; c++) x += in[i * channels + c];
        x /= channels;

        if (finding && s.find_pos < (size_t)FIND_N) {
            g_find_buf[s.find_pos++] = (float)x;
            if (s.find_pos == (size_t)FIND_N) g.find_state.store(HK_FIND_READY, std::memory_order_release);
        }

        if (s.pos >= s.settle) {
            const cpx z1 = std::polar(1.0, -TAU * s.psi);
            cpx z = z1;
            for (int k = 0; k < K; k++) {
                s.acc[k] += x * z;
                z *= z1;
                s.acc_lo[k] += x * s.zlo[k];
                s.acc_hi[k] += x * s.zhi[k];
                s.zlo[k] *= s.rlo[k];   // a segment is at most ~70k samples: no drift worth renormalising
                s.zhi[k] *= s.rhi[k];
            }
            s.sumsq += x * x;
            s.nsq++;
        }
        s.psi += s.f / s.fs;   // s.f can change at a segment boundary inside this buffer
        if (s.psi >= 1.0) s.psi -= 1.0;

        if (++s.pos >= s.settle + s.win) end_segment(s);
    }
}

void hk_set_mode(int mode) {
    if (mode < HK_MODE_MANUAL || mode > HK_MODE_ANC) return;
    g.mode.store(mode);
}
void hk_set_armed(int armed) { g.armed.store(armed ? 1 : 0); }

void hk_set_fundamental(double hz) {
    hz = std::clamp(hz, 20.0, 2000.0);
    if (std::fabs(hz - g.f_user.load()) < 1e-9) return;
    g.f_user.store(hz);
    g.f_gen.fetch_add(1, std::memory_order_release);
}

void hk_set_harmonic(int k, int enabled, float level_db, float phase_deg) {
    if (k < 0 || k >= K) return;
    const double amp = std::min(std::pow(10.0, level_db / 20.0), W_MAX);
    g.w_user[k].store(std::polar(amp, phase_deg * PI / 180.0));
    g.enabled[k].store(enabled ? 1 : 0);
}

void hk_set_master(float gain) { g.master.store(std::clamp(gain, 0.0f, 1.0f)); }
void hk_anc_restart(void) { g.anc_gen.fetch_add(1); }

void hk_get_status(hk_status* out) {
    {
        std::lock_guard<std::mutex> lk(g.st_mu);
        *out = g.st;
    }
    out->mode = g.mode.load();
    out->armed = g.armed.load();
    out->input_active = g.input_active.load();
    if (out->mode == HK_MODE_MANUAL || !out->input_active) out->freq = g.f_user.load();
    out->find_state = g.find_state.load();
    out->dither_floor_db = to_db(DITHER_FRAC);
    out->latency_ms = (float)(reported_latency() * 1000.0);
    if (!out->input_active) {
        out->loop_delay_ms = -1;
        out->tones_on = out->mode == HK_MODE_MANUAL || out->mode == HK_MODE_LOCK;   // free-running without a mic
        out->hum_present = 0;
        out->locked = 0;
        out->anc_state = out->mode == HK_MODE_ANC && out->armed ? HK_ANC_FAILED : HK_ANC_IDLE;
        out->anc_error = out->anc_state == HK_ANC_FAILED ? HK_ANC_ERR_NO_INPUT : HK_ANC_ERR_NONE;
    }
}

void hk_get_harmonic(int k, hk_harmonic_status* out) {
    if (k < 0 || k >= K) { *out = hk_harmonic_status{}; return; }
    {
        std::lock_guard<std::mutex> lk(g.st_mu);
        *out = g.hst[k];
    }
    const bool anc = g.mode.load() == HK_MODE_ANC;
    const cpx w = anc ? g.w_anc[k].load() : g.w_user[k].load();
    out->out_db = to_db(std::abs(w));
    out->out_phase_deg = (float)(std::arg(w) * 180.0 / PI);
    if (!g.input_active.load()) { out->anc_active = 0; out->held = 0; out->mic_db = -180; out->snr_db = 0; }
}

void hk_find_start(void) {
    g.find_gen.fetch_add(1, std::memory_order_relaxed);
    g.find_state.store(HK_FIND_CAPTURING, std::memory_order_release);
}

void hk_find_compute(hk_find_result* r) {
    *r = hk_find_result{};
    if (g.find_state.load(std::memory_order_acquire) != HK_FIND_READY) return;

    const int N = FIND_N;
    const double fs = g.fs_in.load();
    const double bin = fs / N;
    std::vector<cpx> X(N);
    for (int n = 0; n < N; n++) X[n] = g_find_buf[n] * (0.5 - 0.5 * std::cos(TAU * n / (N - 1)));
    g.find_state.store(HK_FIND_IDLE, std::memory_order_relaxed);
    fft(X);

    const int half = N / 2;
    std::vector<double> db(half);
    for (int i = 0; i < half; i++) db[i] = 10.0 * std::log10(std::norm(X[i]) + 1e-30);

    const int lo = std::max(2, (int)std::floor(30.0 / bin));
    const int hi = std::min(half - 50, (int)std::ceil(1200.0 / bin));
    const int R = 40;
    std::vector<double> prom(half, 0.0);
    std::vector<double> win;
    const int top = std::min(half - R - 1, (int)std::ceil(K * 1200.0 / bin) + 4);   // highest harmonic P() reads
    for (int i = std::max(R, lo - 8); i <= top; i++) {
        win.assign(db.begin() + (i - R), db.begin() + (i + R + 1));
        std::nth_element(win.begin(), win.begin() + R, win.end());
        prom[i] = db[i] - win[R];
    }

    auto near = [&](double f) -> double {   // how far the spectrum near f sticks out of the noise
        const int c = (int)std::lround(f / bin);
        double best = 0;
        for (int i = c - 2; i <= c + 2; i++)
            if (i > 0 && i < half) best = std::max(best, prom[i]);
        return best;
    };
    auto P = [&](double f) -> double { const double p = near(f); return p >= 10.0 ? p : 0.0; };

    std::vector<std::pair<double, int>> peaks;
    for (int i = lo; i <= hi; i++)
        if (db[i] >= db[i - 1] && db[i] > db[i + 1] && prom[i] >= 15.0) peaks.push_back({prom[i], i});
    if (peaks.empty()) return;
    std::sort(peaks.rbegin(), peaks.rend());
    if (peaks.size() > 8) peaks.resize(8);

    double best_f0 = 0, best_score = 0;
    for (auto& pk : peaks) {
        for (int d = 1; d <= 4; d++) {
            const double f0 = pk.second * bin / d;
            if (f0 < 30.0) break;
            // A fundamental below the peak has to be a real peak itself. Otherwise a noise bump
            // halfway down wins on the strength of the peak's own harmonics (an octave error).
            if (d > 1 && near(f0) < 15.0) continue;
            double sc = 0;
            for (int k = 1; k <= FIND_SCORE_H; k++) sc += P(k * f0) * (k == 1 ? 1.2 : 1.0);
            if (sc > best_score + 1e-9) { best_score = sc; best_f0 = f0; }
        }
    }
    if (best_score <= 0) return;

    // Refine on the harmonic that stands out most; dividing a higher harmonic down is also more precise.
    int kbest = 1;
    double pbest = -1;
    for (int k = 1; k <= FIND_SCORE_H; k++) {
        const double p = P(k * best_f0);
        if (p > pbest + 1.0) { pbest = p; kbest = k; }
    }
    const int c = (int)std::lround(kbest * best_f0 / bin);
    int ib = c;
    for (int i = c - 2; i <= c + 2; i++)
        if (i > 0 && i < half - 1 && db[i] > db[ib]) ib = i;
    const double a = db[ib - 1], b = db[ib], cc = db[ib + 1];
    const double den = a - 2 * b + cc;
    const double delta = den != 0 ? std::clamp(0.5 * (a - cc) / den, -0.5, 0.5) : 0.0;
    const double f0 = (ib + delta) * bin / kbest;

    r->ok = 1;
    r->f0 = f0;
    for (int k = 0; k < K; k++) r->prominence_db[k] = (float)P((k + 1) * f0);
}

}  // extern "C"
