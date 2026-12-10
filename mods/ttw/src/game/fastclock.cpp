#include "game/fastclock.h"

#include <cctype>
#include <cmath>
#include <cstdio>

namespace ttwds::game {

bool clock_slope_ok(double slope) { return std::isfinite(slope) && slope >= 1e-6 && slope < 1.0; }

uint64_t clock_mul(double slope) {
    if (!clock_slope_ok(slope)) return 0;
    return static_cast<uint64_t>(std::llround(slope * 4294967296.0));
}

void ClockSteer::fitReset(const ClockSample& s) {
    fitCount_ = 0;
    fitNext_ = 0;
    fitPush(s);
}

void ClockSteer::fitPush(const ClockSample& s) {
    fit_[fitNext_] = s;
    fitNext_ = (fitNext_ + 1) % kFitSamples;
    if (fitCount_ < kFitSamples) ++fitCount_;
}

const char* ClockSteer::calibrate(const ClockSample& a, const ClockSample& b, ClockParams& out) {
    if (a.width == UINT64_MAX || b.width == UINT64_MAX) return "no clean reading";
    if (b.tsc <= a.tsc) return "TSC did not advance";
    if (b.qpc <= a.qpc) return "QPC did not advance";
    const double slope = static_cast<double>(b.qpc - a.qpc) / static_cast<double>(b.tsc - a.tsc);
    if (!clock_slope_ok(slope)) return "TSC rate out of range";
    fitReset(a);
    fitPush(b);
    slope_ = slope;
    lastErr_ = 0;
    lastAction_ = SteerAction::Steer;
    // The bias puts the fast clock a hair ahead of the real one, so switching to it never steps back.
    out = ClockParams{b.tsc, b.qpc + kRebaseBiasTicks, clock_mul(slope)};
    return nullptr;
}

ClockParams ClockSteer::steer(const ClockParams& cur, const ClockSample& s, uint64_t nowTsc) {
    if (s.width == UINT64_MAX || slope_ <= 0.0) return cur;  // no usable reading: keep going as is
    if (nowTsc < s.tsc) nowTsc = s.tsc;
    const int64_t err = clock_eval(cur, s.tsc) - s.qpc;
    const int64_t fastNow = clock_eval(cur, nowTsc);  // where readers are when this is published
    lastErr_ = err;
    if (err < -kResyncTicks) {  // behind: jump forward to the real clock (a step forward is harmless)
        lastAction_ = SteerAction::Resync;
        fitReset(s);
        const int64_t realNow = s.qpc + std::llround(static_cast<double>(nowTsc - s.tsc) * slope_);
        return ClockParams{nowTsc, (realNow > fastNow ? realNow : fastNow) + kRebaseBiasTicks, clock_mul(slope_)};
    }
    if (err > kResyncTicks) {  // ahead: never step back; run slow until the real clock catches up
        lastAction_ = SteerAction::CatchUp;
        fitReset(s);
        return ClockParams{nowTsc, fastNow + kRebaseBiasTicks, clock_mul(slope_ * (1.0 - kCatchUpRate))};
    }
    lastAction_ = SteerAction::Steer;
    const ClockSample& oldest = fit_[fitCount_ < kFitSamples ? 0 : fitNext_];
    if (s.tsc > oldest.tsc && s.qpc > oldest.qpc) {
        const double fit = static_cast<double>(s.qpc - oldest.qpc) / static_cast<double>(s.tsc - oldest.tsc);
        if (clock_slope_ok(fit)) slope_ = fit;
    }
    fitPush(s);
    // Each re-anchor adds kRebaseBiasTicks, so aim that much (per horizon) below the real clock:
    // the readings at steering time then average zero error instead of a standing offset.
    const double bias = static_cast<double>(kRebaseBiasTicks) * kSteerHorizonS * 1000.0 / kSteerPeriodMs;
    double adj = -(static_cast<double>(err) + bias) / (kSteerHorizonS * static_cast<double>(kQpcHz));
    const double maxAdj = kMaxSteerPpm * 1e-6;
    if (adj > maxAdj) adj = maxAdj;
    if (adj < -maxAdj) adj = -maxAdj;
    return ClockParams{nowTsc, fastNow + kRebaseBiasTicks, clock_mul(slope_ * (1.0 + adj))};
}

ClockParams ClockSteer::glide(const ClockParams& cur, uint64_t nowTsc) const {
    return ClockParams{nowTsc, clock_eval(cur, nowTsc), clock_mul(slope_ * (1.0 - kGlideRate))};
}

ClockParams ClockSteer::rehook(const ClockParams& cur, const ClockSample& s, uint64_t nowTsc) const {
    if (s.width == UINT64_MAX || slope_ <= 0.0) return cur;
    if (nowTsc < s.tsc) nowTsc = s.tsc;
    const int64_t realNow = s.qpc + std::llround(static_cast<double>(nowTsc - s.tsc) * slope_);
    return ClockParams{nowTsc, realNow + kRehookLeadTicks, clock_mul(slope_)};
}

std::string clock_window_summary(bool hooked, const ClockWindow& w) {
    if (!hooked) return "";
    const uint64_t perSec = w.windowMs ? w.calls * 1000 / w.windowMs : 0;
    char rate[32];
    if (perSec >= 10000)
        std::snprintf(rate, sizeof rate, "%lluk", static_cast<unsigned long long>((perSec + 500) / 1000));
    else
        std::snprintf(rate, sizeof rate, "%llu", static_cast<unsigned long long>(perSec));
    char b[160];
    const double avgUs = w.steps ? static_cast<double>(w.errAbsSumNs) / static_cast<double>(w.steps) / 1000.0 : 0.0;
    char tgt[48] = "";
    if (w.tgtHooked) {
        const uint64_t tgtPerSec = w.windowMs ? w.tgtCalls * 1000 / w.windowMs : 0;
        if (tgtPerSec >= 10000)
            std::snprintf(tgt, sizeof tgt, " tgt %lluk/s", static_cast<unsigned long long>((tgtPerSec + 500) / 1000));
        else
            std::snprintf(tgt, sizeof tgt, " tgt %llu/s", static_cast<unsigned long long>(tgtPerSec));
    }
    int n = std::snprintf(b, sizeof b, " | qpc fast %s/s%s err avg %.2fus max %.2fus", rate, tgt, avgUs,
                          static_cast<double>(w.errMaxNs) / 1000.0);
    if (w.resyncs && n > 0 && static_cast<size_t>(n) < sizeof b)
        std::snprintf(b + n, sizeof b - static_cast<size_t>(n), " resyncs=%llu", static_cast<unsigned long long>(w.resyncs));
    return b;
}

bool qpc_stub_shape_ok(const uint8_t* b, uintptr_t address) {
    return b && (address & 7) == 0 && b[0] == 0xB8 && b[5] == 0xBA && b[10] == 0xFF && b[11] == 0xD2 &&
           b[12] == 0xC2 && b[13] == 0x08 && b[14] == 0x00;
}

uint64_t jmp_patch_bytes(uint64_t original8, uintptr_t functionAddress, uintptr_t target) {
    // 32-bit process: rel32 wraps modulo 2^32, so compute it in 32 bits on any host.
    const uint32_t rel = static_cast<uint32_t>(target) - (static_cast<uint32_t>(functionAddress) + 5u);
    return (original8 & 0xFFFFFF0000000000ull) | (static_cast<uint64_t>(rel) << 8) | 0xE9u;
}

bool tgt_stub_shape_ok(const uint8_t* b, uintptr_t address) {
    if (!b || (address & 7) != 0) return false;
    for (size_t i = 0; i < sizeof kTgtPrologue; ++i)
        if (b[i] != kTgtPrologue[i]) return false;
    return b[0x10] == 0xFF && b[0x11] == 0x15;
}

}  // namespace ttwds::game
