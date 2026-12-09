// Windows glue of main-thread core control (see game/affinity.h). Main thread only.
#include <windows.h>

#include "game/affinity_win.h"
#include "game/log.h"

namespace ttwds::game {

void MainThreadAffinity::init(uint32_t mask, uint32_t reapplyMs, ThreadPriority priority) {
    mask_ = mask;
    iniMask_ = mask;
    if (valid_reapply_ms(static_cast<double>(reapplyMs))) reapplyMs_ = reapplyMs;
    priority_ = priority;
    priorityPending_ = priority != ThreadPriority::Normal;
}

void MainThreadAffinity::apply(uint64_t nowMs, uint32_t expected) {
    attempted_ = true;
    lastApplyMs_ = nowMs;  // a failure retries next period, not every frame
    ++applies_;
    const DWORD_PTR prev = SetThreadAffinityMask(GetCurrentThread(), static_cast<DWORD_PTR>(mask_));
    if (prev == 0) {
        ++failures_;
        if (!failureLogged_) {
            failureLogged_ = true;
            log_.info("affinity: SetThreadAffinityMask(%s) failed (%lu); retrying every %u ms",
                      cpu_mask_hex(mask_).c_str(), GetLastError(), static_cast<unsigned>(reapplyMs_));
        }
        return;
    }
    const auto prevMask = static_cast<uint32_t>(prev);
    if (!everApplied_) {
        everApplied_ = true;
        originalMask_ = prevMask;
        log_.info("affinity: main thread mask %s -> %s (re-applied every %u ms)", cpu_mask_hex(prevMask).c_str(),
                  cpu_mask_hex(mask_).c_str(), static_cast<unsigned>(reapplyMs_));
    } else if (prevMask != expected) {
        ++rewrites_;  // something (the vendor service) changed it since our last apply
        ++hist_.rewrites;
    }
}

void MainThreadAffinity::applyPriority() {
    const int p = priority_ == ThreadPriority::Highest ? THREAD_PRIORITY_HIGHEST : THREAD_PRIORITY_NORMAL;
    if (SetThreadPriority(GetCurrentThread(), p))
        log_.info("affinity: main thread priority %s", thread_priority_name(priority_));
    else
        log_.info("affinity: SetThreadPriority(%s) failed (%lu)", thread_priority_name(priority_), GetLastError());
}

void MainThreadAffinity::restore() {
    if (everApplied_ && originalMask_ != 0) {
        if (SetThreadAffinityMask(GetCurrentThread(), static_cast<DWORD_PTR>(originalMask_)) != 0)
            log_.info("affinity: stopped managing; main thread mask restored to %s", cpu_mask_hex(originalMask_).c_str());
        else
            log_.info("affinity: stopped managing; restoring %s failed (%lu)", cpu_mask_hex(originalMask_).c_str(),
                      GetLastError());
    } else {
        log_.info("affinity: stopped managing (the mask was never applied)");
    }
    attempted_ = false;
    everApplied_ = false;
    originalMask_ = 0;
}

const char* MainThreadAffinity::configure(const AffinityChange& c) {
    if (c.mask && *c.mask != 0) {
        DWORD_PTR processMask = 0, systemMask = 0;
        if (GetProcessAffinityMask(GetCurrentProcess(), &processMask, &systemMask) &&
            (static_cast<DWORD_PTR>(*c.mask) & ~processMask) != 0)
            return "mask outside the process cpus";  // SetThreadAffinityMask would refuse it
    }
    if (c.reapplyMs) reapplyMs_ = *c.reapplyMs;
    if (c.priority && *c.priority != priority_) {
        priority_ = *c.priority;
        priorityPending_ = false;
        applyPriority();
    }
    if (c.mask && *c.mask != mask_) {
        if (*c.mask == 0) {
            mask_ = 0;
            restore();
        } else {
            const uint32_t previous = mask_;
            mask_ = *c.mask;
            failureLogged_ = false;
            apply(GetTickCount64(), previous);  // now, not at the next period: the A/B starts on this frame
        }
    }
    return nullptr;
}

AffinityStatus MainThreadAffinity::status() const {
    AffinityStatus s;
    s.mask = mask_;
    s.reapplyMs = reapplyMs_;
    s.priority = priority_;
    s.originalMask = originalMask_;
    s.iniMask = iniMask_;
    s.applies = applies_;
    s.failures = failures_;
    s.rewrites = rewrites_;
    s.cpu = lastCpu_;
    return s;
}

void MainThreadAffinity::onFrame(uint64_t nowMs) {
    if (priorityPending_) {
        priorityPending_ = false;
        applyPriority();
    }
    if (mask_ != 0 && reapply_due(nowMs, lastApplyMs_, reapplyMs_, attempted_)) apply(nowMs, mask_);
    lastCpu_ = static_cast<uint32_t>(GetCurrentProcessorNumber());
    hist_.add(lastCpu_, mask_);
}

}  // namespace ttwds::game
