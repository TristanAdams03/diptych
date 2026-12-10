// Portable core of the fast QueryPerformanceCounter (game/fastclock.h): fixed-point evaluation,
// calibration, steering against a fake real clock (noise, rate drift, device sleep), continuity
// across re-anchors, the ntdll stub check and the DXVK limiter decision.
#include <doctest/doctest.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <random>
#include <string>

#include "game/fastclock.h"

using namespace ttwds::game;

namespace {

// Reference for the 32.32 evaluation: floor(a * b / 2^32) through a full 64x64 -> 128-bit
// schoolbook product (portable: MSVC has no __int128). Exact while the result fits 64 bits.
uint64_t mul_shr32(uint64_t a, uint64_t b) {
    const uint64_t m = 0xffffffffu;
    const uint64_t p0 = (a & m) * (b & m), p1 = (a & m) * (b >> 32), p2 = (a >> 32) * (b & m), p3 = (a >> 32) * (b >> 32);
    const uint64_t mid = (p0 >> 32) + (p1 & m) + (p2 & m);
    const uint64_t lo = (p0 & m) | (mid << 32);
    const uint64_t hi = p3 + (p1 >> 32) + (p2 >> 32) + (mid >> 32);
    return (hi << 32) | (lo >> 32);
}

// FEX's RDTSC on the Thor: CNTVCT (19.2 MHz) x 64 = 1228.8 MHz.
constexpr long double kTscHz = 1228800000.0L;

// A real QPC (10 MHz) and a TSC, with a rate that can change (piecewise linear, continuous) and
// a real clock that can jump (device sleep). read() returns one bracketed reading like the worker's.
struct FakeClocks {
    long double slope = static_cast<long double>(kQpcHz) / kTscHz;  // real ticks per TSC tick
    long double offset = 123456789.0L;                                  // real = offset + tsc * slope
    uint64_t tsc = 5000000000ull;
    std::mt19937 rng{42};

    int64_t real(uint64_t t) const {
        return static_cast<int64_t>(std::floor(offset + static_cast<long double>(t) * slope));
    }
    // ~100-170 ns brackets; the syscall lands anywhere inside.
    ClockSample read() {
        const uint64_t width = 120 + rng() % 90;
        const uint64_t before = tsc;
        const uint64_t at = before + rng() % (width + 1);
        tsc = before + width;
        return clock_bracket(before, real(at), tsc);
    }
    void advanceMs(double ms) { tsc += static_cast<uint64_t>(ms * static_cast<double>(kTscHz) / 1000.0); }
    void setRatePpm(double ppm) {  // relative to nominal, continuous at the current tsc
        const long double nominal = static_cast<long double>(kQpcHz) / kTscHz;
        const long double next = nominal * (1.0L + static_cast<long double>(ppm) * 1e-6L);
        offset += static_cast<long double>(tsc) * (slope - next);
        slope = next;
    }
    void jumpRealMs(double ms) { offset += static_cast<long double>(ms) * 10000.0L; }
};

ClockSample best(FakeClocks& f, int n) {
    return clock_best_sample(n, [&] { return f.read(); });
}

// The hook re-checks the params pointer after its TSC read, so a value comes from the params in
// force at its TSC instant: old before the publish instant T (= next.t0), next from T on. Across
// the switch, time never goes back (also for a reader whose TSC read lands a little after the
// worker's own TSC read of T, before its store).
void check_switch_monotonic(const ClockParams& old, const ClockParams& next) {
    const uint64_t t = next.t0;
    for (uint64_t x : {t - 5000, t - 37, t - 1, t, t + 20}) {
        for (uint64_t y : {t, t + 1, t + 25, t + 250, t + 5000}) {
            if (y < x) continue;
            CHECK_MESSAGE(clock_eval(next, y) >= clock_eval(old, x), "x-t=", static_cast<int64_t>(x - t),
                          " y-t=", static_cast<int64_t>(y - t));
        }
    }
}

// One steering step as the worker does it: the reading, then publish a few hundred ns later.
ClockParams steer_step(ClockSteer& steer, const ClockParams& cur, FakeClocks& f) {
    const ClockSample s = best(f, 5);
    f.tsc += 300;
    return steer.steer(cur, s, f.tsc);
}

}  // namespace

TEST_CASE("fast QPC mode names and when it is wanted") {
    AutoMode m = AutoMode::Off;
    CHECK(parse_auto_mode("AUTO", m));
    CHECK(m == AutoMode::Auto);
    CHECK(parse_auto_mode("on", m));
    CHECK(m == AutoMode::On);
    CHECK(parse_auto_mode("Off", m));
    CHECK(m == AutoMode::Off);
    CHECK_FALSE(parse_auto_mode("yes", m));
    CHECK(m == AutoMode::Off);
    CHECK(std::string(auto_mode_name(AutoMode::Auto)) == "auto");
    CHECK(fast_qpc_wanted(AutoMode::Auto, true));
    CHECK_FALSE(fast_qpc_wanted(AutoMode::Auto, false));
    CHECK(fast_qpc_wanted(AutoMode::On, false));
    CHECK_FALSE(fast_qpc_wanted(AutoMode::Off, true));
}

TEST_CASE("clock_eval: exact floor of the 32.32 product, either side of t0") {
    const double slope = 10000000.0 / 1228800000.0;
    ClockParams p{1000000000000ull, 987654321, clock_mul(slope)};
    REQUIRE(p.mul > 0);
    REQUIRE(p.mul < (1ull << 32));
    for (uint64_t d : {0ull, 1ull, 122ull, 123ull, 1228800000ull, 86400ull * 1228800000ull, (1ull << 40) + 12345,
                       (1ull << 62) - 1}) {
        const uint64_t v = mul_shr32(d, p.mul);
        const int64_t want = p.q0 + static_cast<int64_t>(v);
        CHECK(clock_eval(p, p.t0 + d) == want);
        const int64_t wantBack = p.q0 - static_cast<int64_t>(v);
        if (d <= p.t0) CHECK(clock_eval(p, p.t0 - d) == wantBack);
    }
    // A day at 1228.8 MHz is 864 billion ticks of 100 ns, within the 32.32 quantum of mul
    // (1/mul ~ 2.9e-8 relative: ~0.8 ms a day free-running; steering every 2 s absorbs it).
    CHECK(static_cast<double>(clock_eval(p, p.t0 + 86400ull * 1228800000ull) - p.q0) ==
          doctest::Approx(864000000000.0).epsilon(3e-8));
    // Monotonic in tsc, through t0.
    int64_t prev = clock_eval(p, p.t0 - 5000);
    for (uint64_t t = p.t0 - 5000; t < p.t0 + 5000; t += 7) {
        const int64_t v = clock_eval(p, t);
        CHECK(v >= prev);
        prev = v;
    }
}

TEST_CASE("slope range, mul rounding and bracketed readings") {
    CHECK(clock_slope_ok(10000000.0 / 1228800000.0));
    CHECK(clock_slope_ok(10000000.0 / 3000000000.0));
    CHECK_FALSE(clock_slope_ok(1.0));     // a TSC at 10 MHz: no headroom in 32.32
    CHECK_FALSE(clock_slope_ok(0.0));
    CHECK_FALSE(clock_slope_ok(-0.01));
    CHECK_FALSE(clock_slope_ok(1e-7));    // a 100 THz TSC is not real
    CHECK_FALSE(clock_slope_ok(std::nan("")));
    CHECK(clock_mul(0.5) == (1ull << 31));
    CHECK(clock_mul(2.0) == 0);

    const ClockSample s = clock_bracket(1000, 77, 1200);
    CHECK(s.tsc == 1100);
    CHECK(s.qpc == 77);
    CHECK(s.width == 200);
    CHECK(clock_bracket(1200, 77, 1000).width == UINT64_MAX);  // TSC went backwards: no reading
    int i = 0;
    const uint64_t widths[] = {300, 120, 500, 121};
    const ClockSample b = clock_best_sample(4, [&] {
        const uint64_t w = widths[i++];
        return clock_bracket(10000, static_cast<int64_t>(w), 10000 + w);
    });
    CHECK(b.width == 120);
    CHECK(b.qpc == 120);
}

TEST_CASE("calibration: anchors at the second reading, refuses unusable clocks") {
    FakeClocks f;
    ClockSteer steer;
    const ClockSample a = best(f, 7);
    f.advanceMs(kCalibrateMs);
    const ClockSample b = best(f, 7);
    ClockParams p;
    REQUIRE(steer.calibrate(a, b, p) == nullptr);
    CHECK(steer.tscMhz() == doctest::Approx(1228.8).epsilon(1e-6));
    CHECK(p.t0 == b.tsc);
    CHECK(p.q0 == b.qpc + kRebaseBiasTicks);  // a hair ahead: hooking in never steps back
    CHECK(std::llabs(clock_eval(p, b.tsc + 1228800) - f.real(b.tsc + 1228800)) <= 3);  // 1 ms later

    ClockParams untouched{1, 2, 3};
    ClockSteer s2;
    CHECK(std::string(s2.calibrate(b, a, untouched)) == "TSC did not advance");
    ClockSample flat = b;
    flat.qpc = a.qpc;
    CHECK(std::string(s2.calibrate(a, flat, untouched)) == "QPC did not advance");
    CHECK(std::string(s2.calibrate(ClockSample{}, b, untouched)) == "no clean reading");
    ClockSample slow = b;  // QPC advancing as fast as a 10 MHz TSC: slope 1, out of range
    slow.qpc = a.qpc + static_cast<int64_t>(b.tsc - a.tsc);
    CHECK(std::string(s2.calibrate(a, slow, untouched)) == "TSC rate out of range");
    CHECK(untouched.mul == 3);
}

TEST_CASE("steering: tracks the real clock within a few ticks, follows rate changes, never steps back") {
    FakeClocks f;
    ClockSteer steer;
    const ClockSample a = best(f, 7);
    f.advanceMs(kCalibrateMs);
    ClockParams p;
    REQUIRE(steer.calibrate(a, best(f, 7), p) == nullptr);

    int64_t maxErrLate = 0;
    for (int step = 1; step <= 400; ++step) {
        if (step == 150) f.setRatePpm(30.0);   // NTP slews the host clock
        if (step == 260) f.setRatePpm(-15.0);
        f.advanceMs(kSteerPeriodMs);
        const ClockParams next = steer_step(steer, p, f);
        CHECK(steer.lastAction() == SteerAction::Steer);
        check_switch_monotonic(p, next);
        // Mid-period accuracy, measured against the real clock directly.
        const uint64_t mid = next.t0 + static_cast<uint64_t>(kTscHz);  // 1 s into the next period
        const int64_t midErr = clock_eval(next, mid) - f.real(mid);
        const bool settled = (step > 20 && step < 150) || (step > 180 && step < 260) || step > 290;
        if (settled) {
            maxErrLate = std::max<int64_t>(maxErrLate, std::llabs(midErr));
            CHECK_MESSAGE(std::llabs(steer.lastErrTicks()) <= 5, "step ", step, " err ", steer.lastErrTicks());
        }
        // Right after a rate change the proportional step lags (peak ~ step x 4 s x 10 MHz:
        // 30 ppm -> ~120 us) until the ~30 s fit catches up; far from the 1 ms resync threshold.
        CHECK(std::llabs(steer.lastErrTicks()) < kResyncTicks / 4);
        p = next;
    }
    CHECK(maxErrLate <= 5);  // <= 0.5 us between steering steps once settled
}

TEST_CASE("steering: behind by more than 1 ms (device slept) jumps forward to the real clock") {
    FakeClocks f;
    ClockSteer steer;
    const ClockSample a = best(f, 7);
    f.advanceMs(kCalibrateMs);
    ClockParams p;
    REQUIRE(steer.calibrate(a, best(f, 7), p) == nullptr);
    for (int i = 0; i < 5; ++i) {
        f.advanceMs(kSteerPeriodMs);
        p = steer_step(steer, p, f);
    }
    f.jumpRealMs(50.0);  // the real clock moved on while the TSC did not
    f.advanceMs(kSteerPeriodMs);
    const ClockSample s = best(f, 5);
    f.tsc += 300;
    const ClockParams next = steer.steer(p, s, f.tsc);
    CHECK(steer.lastAction() == SteerAction::Resync);
    CHECK(steer.lastErrTicks() < -kResyncTicks);
    CHECK(std::llabs(next.q0 - kRebaseBiasTicks - f.real(next.t0)) <= 2);  // on the real clock again
    CHECK(clock_eval(next, next.t0) > clock_eval(p, next.t0));  // forward
    // Then back to normal steering, accurate again.
    p = next;
    for (int i = 0; i < 6; ++i) {
        f.advanceMs(kSteerPeriodMs);
        p = steer_step(steer, p, f);
        CHECK(steer.lastAction() == SteerAction::Steer);
    }
    CHECK(std::llabs(steer.lastErrTicks()) <= 5);
}

TEST_CASE("steering: ahead by more than 1 ms runs slow until caught up, never stepping back") {
    FakeClocks f;
    ClockSteer steer;
    const ClockSample a = best(f, 7);
    f.advanceMs(kCalibrateMs);
    ClockParams p;
    REQUIRE(steer.calibrate(a, best(f, 7), p) == nullptr);
    for (int i = 0; i < 5; ++i) {
        f.advanceMs(kSteerPeriodMs);
        p = steer_step(steer, p, f);
    }
    f.jumpRealMs(-250.0);  // the fast clock is now 250 ms ahead of the real one
    int catchUps = 0;
    for (int i = 0; i < 12; ++i) {
        f.advanceMs(kSteerPeriodMs);
        const ClockParams next = steer_step(steer, p, f);
        CHECK(clock_eval(next, next.t0) >= clock_eval(p, next.t0));  // no step back, ever
        check_switch_monotonic(p, next);
        if (steer.lastAction() == SteerAction::CatchUp) {
            ++catchUps;
            CHECK(next.mul == clock_mul(steer.slope() * (1.0 - kCatchUpRate)));
        }
        p = next;
    }
    CHECK(catchUps == 3);  // 5% of 2 s = 100 ms per step: 250 ms takes three
    CHECK(steer.lastAction() == SteerAction::Steer);
    CHECK(std::llabs(steer.lastErrTicks()) <= 5);
}

TEST_CASE("steering: the correction is capped at 200 ppm, and a missing reading changes nothing") {
    FakeClocks f;
    ClockSteer steer;
    const ClockSample a = best(f, 7);
    f.advanceMs(kCalibrateMs);
    ClockParams p;
    REQUIRE(steer.calibrate(a, best(f, 7), p) == nullptr);
    f.advanceMs(kSteerPeriodMs);
    const ClockSample s = best(f, 5);
    ClockParams skewed = p;
    skewed.q0 += 9000;  // 0.9 ms ahead: steered (not a resync), but only at the cap
    const ClockParams next = steer.steer(skewed, s, s.tsc + 300);
    CHECK(steer.lastAction() == SteerAction::Steer);
    const double ratio = static_cast<double>(next.mul) / static_cast<double>(clock_mul(steer.slope()));
    CHECK(ratio == doctest::Approx(1.0 - kMaxSteerPpm * 1e-6).epsilon(1e-7));

    const ClockParams same = steer.steer(next, ClockSample{}, s.tsc + 600);
    CHECK(same.t0 == next.t0);
    CHECK(same.q0 == next.q0);
    CHECK(same.mul == next.mul);
}

TEST_CASE("clock window summary for the perf line") {
    ClockWindow w;
    w.windowMs = 30000;
    w.calls = 36000000;  // 1.2M/s
    w.steps = 15;
    w.errAbsSumNs = 15 * 120;
    w.errMaxNs = 310;
    CHECK(clock_window_summary(true, w) == " | qpc fast 1200k/s err avg 0.12us max 0.31us");
    w.calls = 9000;  // 300/s
    w.resyncs = 1;
    CHECK(clock_window_summary(true, w) == " | qpc fast 300/s err avg 0.12us max 0.31us resyncs=1");
    CHECK(clock_window_summary(false, w).empty());
    CHECK(clock_window_summary(true, ClockWindow{}) == " | qpc fast 0/s err avg 0.00us max 0.00us");
    ClockWindow t;
    t.windowMs = 30000;
    t.calls = 9360000;    // 312k/s
    t.tgtHooked = true;
    t.tgtCalls = 7350000;  // 245k/s
    t.steps = 15;
    t.errAbsSumNs = 15 * 80;
    t.errMaxNs = 200;
    CHECK(clock_window_summary(true, t) == " | qpc fast 312k/s tgt 245k/s err avg 0.08us max 0.20us");
    t.tgtCalls = 3000;  // 100/s
    CHECK(clock_window_summary(true, t) == " | qpc fast 312k/s tgt 100/s err avg 0.08us max 0.20us");
}

TEST_CASE("ntdll stub: exact Wine i386 shape and the 8-byte hook") {
    // Proton 10 i386 ntdll!NtQueryPerformanceCounter (RVA 0x49C48, image base 0x7BC00000).
    const uint8_t wine[16] = {0xb8, 0x93, 0x00, 0x00, 0x00, 0xba, 0xc8, 0xa2, 0xc4, 0x7b,
                              0xff, 0xd2, 0xc2, 0x08, 0x00, 0x90};
    const uintptr_t at = 0x7BC49C48;
    CHECK(qpc_stub_shape_ok(wine, at));
    CHECK_FALSE(qpc_stub_shape_ok(wine, at + 4));  // not 8-byte aligned: no single atomic swap
    CHECK_FALSE(qpc_stub_shape_ok(nullptr, at));
    uint8_t hooked[16];
    std::memcpy(hooked, wine, 16);
    hooked[0] = 0xE9;  // someone (an older ttw_fastclock.dll?) got there first
    CHECK_FALSE(qpc_stub_shape_ok(hooked, at));
    uint8_t ret4[16];
    std::memcpy(ret4, wine, 16);
    ret4[13] = 0x04;  // a stub with another argument count
    CHECK_FALSE(qpc_stub_shape_ok(ret4, at));

    uint64_t orig8 = 0;
    std::memcpy(&orig8, wine, 8);
    const uint64_t h = jmp_patch_bytes(orig8, at, 0x10001230);
    uint8_t hb[8];
    std::memcpy(hb, &h, 8);
    CHECK(hb[0] == 0xE9);
    int32_t rel = 0;
    std::memcpy(&rel, hb + 1, 4);
    CHECK(static_cast<uint32_t>(at + 5 + static_cast<uint32_t>(rel)) == 0x10001230u);  // wraps in 32 bits
    CHECK(hb[5] == 0xba);
    CHECK(hb[6] == 0xc8);
    CHECK(hb[7] == 0xa2);
}

TEST_CASE("timeGetTime: exact Wine value from a QPC reading, without a 64-bit division") {
    // mulhi64 against an independent long multiplication in 16-bit limbs.
    auto hi_ref = [](uint64_t a, uint64_t b) {
        uint64_t limbs[8] = {};
        for (int i = 0; i < 4; ++i)
            for (int j = 0; j < 4; ++j) limbs[i + j] += ((a >> (16 * i)) & 0xffff) * ((b >> (16 * j)) & 0xffff);
        for (int k = 0; k < 7; ++k) {
            limbs[k + 1] += limbs[k] >> 16;
            limbs[k] &= 0xffff;
        }
        return limbs[4] | (limbs[5] << 16) | (limbs[6] << 32) | (limbs[7] << 48);
    };
    std::mt19937_64 rng(7);
    for (uint64_t a : {0ull, 1ull, ~0ull, 1ull << 63, 0xD1B71758E219652Cull})
        for (uint64_t b : {0ull, 1ull, ~0ull, 0xffffffffull, 0xD1B71758E219652Cull}) CHECK(mulhi64(a, b) == hi_ref(a, b));
    for (int i = 0; i < 20000; ++i) {
        const uint64_t a = rng(), b = rng();
        REQUIRE(mulhi64(a, b) == hi_ref(a, b));
    }
    // floor(qpc / 10000): boundaries, the top of the range, and random values.
    for (int64_t q : {int64_t{0}, int64_t{1}, int64_t{9999}, int64_t{10000}, int64_t{10001}, int64_t{19999},
                      int64_t{42949672950000}, int64_t{42949672959999}, int64_t{42949672960000},
                      INT64_MAX, INT64_MAX - 9999, INT64_MAX / 10000 * 10000, INT64_MAX / 10000 * 10000 - 1})
        CHECK_MESSAGE(qpc_to_tgt_ms(q) == static_cast<uint32_t>(q / 10000), q);
    for (int i = 0; i < 200000; ++i) {
        const int64_t q = static_cast<int64_t>(rng() >> 1);
        REQUIRE(qpc_to_tgt_ms(q) == static_cast<uint32_t>(q / 10000));
    }
    // Wine's own formula, (DWORD)(qpc * 1000 / 10^7), for a realistic uptime (days of 10 MHz ticks).
    for (int64_t q = 0; q < 10000000LL * 86400 * 3; q += 9999991)
        REQUIRE(qpc_to_tgt_ms(q) == static_cast<uint32_t>(static_cast<uint64_t>(q) * 1000 / 10000000));
    // Wraps like Wine's after 2^32 ms (~49.7 days).
    CHECK(qpc_to_tgt_ms(42949672960000) == 0u);
}

TEST_CASE("timeGetTime: exact Wine i386 shape and when it is hooked") {
    // Proton 10 i386 winmm!timeGetTime (RVA 0x11240, image base 0x10000000), first 0x14 bytes.
    const uint8_t wine[0x14] = {0x66, 0x90, 0x55, 0x89, 0xe5, 0x83, 0xe4, 0xf8, 0x83, 0xec,
                                0x10, 0x8d, 0x44, 0x24, 0x08, 0x50, 0xff, 0x15, 0xa4, 0x93};
    const uintptr_t at = 0x10011240;
    CHECK(tgt_stub_shape_ok(wine, at));
    CHECK_FALSE(tgt_stub_shape_ok(wine, at + 2));
    CHECK_FALSE(tgt_stub_shape_ok(nullptr, at));
    uint8_t other[0x14];
    std::memcpy(other, wine, sizeof other);
    other[0] = 0xE9;  // already hooked
    CHECK_FALSE(tgt_stub_shape_ok(other, at));
    std::memcpy(other, wine, sizeof other);
    other[0x11] = 0xd0;  // no call [IAT] at +0x10: a different build
    CHECK_FALSE(tgt_stub_shape_ok(other, at));
    std::memcpy(other, wine, sizeof other);
    other[5] = 0x56;  // timeGetSystemTime's prologue (push esi) at the same place
    CHECK_FALSE(tgt_stub_shape_ok(other, at));

    uint64_t orig8 = 0;
    std::memcpy(&orig8, wine, 8);
    uint8_t hb[8];
    const uint64_t h = jmp_patch_bytes(orig8, at, 0x0F001000);
    std::memcpy(hb, &h, 8);
    CHECK(hb[0] == 0xE9);
    CHECK(hb[5] == 0x83);  // and esp, -8 at +5 survives for a thread already past +5
    CHECK(hb[6] == 0xe4);
    CHECK(hb[7] == 0xf8);

    CHECK(fast_tgt_wanted(AutoMode::Auto, true, true));
    CHECK_FALSE(fast_tgt_wanted(AutoMode::Auto, true, false));  // native x86: boundaries at +2/+3
    CHECK(fast_tgt_wanted(AutoMode::On, true, false));
    CHECK_FALSE(fast_tgt_wanted(AutoMode::On, false, true));    // no QPC hook, no fast clock
    CHECK_FALSE(fast_tgt_wanted(AutoMode::Off, true, true));
}

TEST_CASE("DXVK limiter: off only with our cap on and DXVK_FRAME_RATE unset") {
    CHECK(should_disable_dxvk_limiter(true, 59.7477, ""));
    CHECK_FALSE(should_disable_dxvk_limiter(true, 0.0, ""));      // no pacer of ours: DXVK may limit
    CHECK_FALSE(should_disable_dxvk_limiter(false, 59.7477, ""));  // DisableDxvkLimiter=off
    CHECK_FALSE(should_disable_dxvk_limiter(true, 59.7477, "60"));  // an explicit value wins
    CHECK_FALSE(should_disable_dxvk_limiter(true, 59.7477, "0"));
}

TEST_CASE("live unhook: the glide gets the fast clock clearly behind the real one, continuously") {
    FakeClocks f;
    ClockSteer steer;
    const ClockSample a = best(f, 7);
    f.advanceMs(kCalibrateMs);
    ClockParams p;
    REQUIRE(steer.calibrate(a, best(f, 7), p) == nullptr);
    for (int i = 0; i < 5; ++i) {
        f.advanceMs(kSteerPeriodMs);
        p = steer_step(steer, p, f);
    }
    p.q0 += 900;  // worst case: 90 us ahead (just after a rate change)
    const ClockParams g = steer.glide(p, f.tsc);
    check_switch_monotonic(p, g);
    CHECK(static_cast<double>(g.mul) == doctest::Approx(static_cast<double>(clock_mul(steer.slope())) * (1.0 - kGlideRate)).epsilon(1e-6));
    // How long until the fast clock is kGlideMarginTicks behind: well inside kGlideMaxMs.
    double ms = 0.0;
    while (clock_eval(g, f.tsc) - f.real(f.tsc) >= -kGlideMarginTicks) {
        f.advanceMs(0.1);
        ms += 0.1;
        REQUIRE(ms < kGlideMaxMs);
    }
    CHECK(ms < 3.0);  // (90 + 20) us at 5%: ~2.2 ms
    // Unhooked there, every caller steps forward onto the real clock.
    CHECK(f.real(f.tsc) > clock_eval(g, f.tsc));
}

TEST_CASE("live re-hook: anchored a few ticks ahead of the real clock") {
    FakeClocks f;
    ClockSteer steer;
    const ClockSample a = best(f, 7);
    f.advanceMs(kCalibrateMs);
    ClockParams p;
    REQUIRE(steer.calibrate(a, best(f, 7), p) == nullptr);
    f.advanceMs(kSteerPeriodMs);
    p = steer_step(steer, p, f);
    p.q0 -= 300;  // the glide left it 30 us behind
    f.advanceMs(500.0);
    const ClockSample s = best(f, 5);
    f.tsc += 300;
    const ClockParams r = steer.rehook(p, s, f.tsc);
    const int64_t lead = clock_eval(r, f.tsc) - f.real(f.tsc);
    CHECK(lead >= 1);                       // callers coming from the real clock step forward
    CHECK(lead <= kRehookLeadTicks + 2);    // ... by a hair
    const ClockParams same = steer.rehook(p, ClockSample{}, f.tsc);  // no reading: nothing changes
    CHECK(same.q0 == p.q0);
    CHECK(same.t0 == p.t0);
}
