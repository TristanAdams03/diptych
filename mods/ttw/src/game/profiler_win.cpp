// Windows glue of the sampling slow-frame profiler (see game/profiler.h for the design).
//
// The sampler thread sleeps (prof_sleep_ms), then, in hitch mode, reads only the published frame
// start and the clock: until the running frame is >= ArmMs old it never touches the main thread.
// Sampling = SuspendThread(main) -> GetThreadContext -> copy up to 16 stack dwords ->
// ResumeThread -> push into the ring. Between SuspendThread and ResumeThread it only calls
// GetThreadContext, reads an atomic and memcpys from the main thread's own stack: no heap, no
// logging, no locks (the main thread may be holding the heap or loader lock). The stack copy is
// bounds-checked against the main thread's live TIB (StackLimit..StackBase), so it can never fault
// and never needs SEH.
#include <windows.h>
#include <mmsystem.h>  // timeBeginPeriod: 1 ms Sleep granularity for the sampler on Windows
#include <psapi.h>

#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "game/log.h"
#include "game/pacer.h"  // ticks_to_ns
#include "game/profiler_win.h"

#pragma comment(lib, "psapi.lib")
#pragma comment(lib, "winmm.lib")

namespace ttwds::game {

struct SamplingProfiler::Impl {
    static constexpr uint32_t kRingSize = 2048;
    static constexpr uint32_t kMaxConsecutiveFailures = 50;  // then the sampler gives up (main logs once)
    static constexpr uint32_t kModuleRefreshWindows = 10;    // re-read the module list at most every ~5 min

    explicit Impl(Logger& l) : logger(l) {}

    Logger& logger;
    int64_t freq = 0;
    double thresholdMs = 20.0;
    double armMs = 25.0;
    bool on = false;

    // ---- shared with the sampler thread ----
    SpscRing<ProfSample, kRingSize> ring;
    std::atomic<bool> stop{false};
    std::atomic<bool> failed{false};
    std::atomic<bool> paceWait{false};
    std::atomic<bool> backoff{false};
    std::atomic<uint8_t> mode{static_cast<uint8_t>(ProfMode::Hitch)};
    std::atomic<int64_t> armNs{25000000};
    std::atomic<uint32_t> sampleMs{2};
    std::atomic<int64_t> frameStartNs{0};  // start of the running frame (QPC ns), 0 = none yet
    std::atomic<uint64_t> samples{0}, failures{0}, suspendSumNs{0}, suspendMaxNs{0};
    HANDLE mainThread = nullptr;
    const NT_TIB* mainTib = nullptr;

    // ---- main thread only ----
    HANDLE thread = nullptr;
    ModuleMap modules;
    int64_t lastFrameNs = 0;
    ProfAggregate frame, normal, slow;
    uint64_t normalFrames = 0, slowFrames = 0, sampledSlowFrames = 0, paceWaitSamples = 0;
    ProfLineBudget budget;
    bool backoffLogged = false;
    bool zombie = false;  // a sampler that did not stop in time may still push: never start a second one
    uint32_t refreshCooldown = 0;

    ProfMode currentMode() const { return static_cast<ProfMode>(mode.load(std::memory_order_relaxed)); }
    uint32_t intervalMs() const {
        return prof_sleep_ms(currentMode(), true, sampleMs.load(std::memory_order_relaxed),
                             backoff.load(std::memory_order_relaxed));
    }

    int64_t nowNs() const {
        LARGE_INTEGER t{};
        QueryPerformanceCounter(&t);
        return ticks_to_ns(t.QuadPart, freq);
    }

    // Sampler thread: one more failed suspend/context read; true when it is time to give up.
    bool fail(uint32_t& consecutive) {
        failures.fetch_add(1, std::memory_order_relaxed);
        if (++consecutive < kMaxConsecutiveFailures) return false;
        failed.store(true, std::memory_order_release);
        return true;
    }

    void captureModules();
    const char* start();
    void stopSampler();
    void resetWindow() {
        normal.reset();
        slow.reset();
        frame.reset();
        normalFrames = slowFrames = sampledSlowFrames = paceWaitSamples = 0;
        budget.reset();
    }
};

namespace {

uint32_t addr32(const void* p) { return static_cast<uint32_t>(reinterpret_cast<uintptr_t>(p)); }

// A loaded image's code from its in-memory PE section table: the ".text" section when textOnly,
// else the span of every executable section. False if the headers don't look like a PE image.
bool pe_code_range(HMODULE mod, bool textOnly, uint32_t& begin, uint32_t& end) {
    if (!mod) return false;
    const auto* base = reinterpret_cast<const unsigned char*>(mod);
    const auto* dos = reinterpret_cast<const IMAGE_DOS_HEADER*>(base);
    if (dos->e_magic != IMAGE_DOS_SIGNATURE || dos->e_lfanew <= 0) return false;
    const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS32*>(base + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE) return false;
    const auto* sec = reinterpret_cast<const IMAGE_SECTION_HEADER*>(
        reinterpret_cast<const unsigned char*>(&nt->OptionalHeader) + nt->FileHeader.SizeOfOptionalHeader);
    uint32_t lo = 0xFFFFFFFFu, hi = 0;
    for (WORD i = 0; i < nt->FileHeader.NumberOfSections; ++i) {
        const bool pick = textOnly ? std::memcmp(sec[i].Name, ".text", 6) == 0  // 8-byte name, NUL-padded
                                   : (sec[i].Characteristics & IMAGE_SCN_MEM_EXECUTE) != 0;
        if (!pick) continue;
        const uint32_t b = addr32(base) + sec[i].VirtualAddress;
        const uint32_t e = b + sec[i].Misc.VirtualSize;
        if (b < lo) lo = b;
        if (e > hi) hi = e;
        if (textOnly) break;
    }
    if (hi <= lo) return false;
    begin = lo;
    end = hi;
    return true;
}

// Up to kProfStackDwords dwords from [esp] towards the stack base. The main thread is suspended,
// so its TIB is stable; [esp, StackBase) is committed, so the memcpy cannot fault.
void copy_stack(const NT_TIB* tib, DWORD esp, ProfSample& s) {
    if (!tib) return;
    const uintptr_t lo = reinterpret_cast<uintptr_t>(tib->StackLimit);
    const uintptr_t hi = reinterpret_cast<uintptr_t>(tib->StackBase);
    const uintptr_t sp = esp;
    if (sp < lo || sp >= hi || (sp & 3u) != 0) return;
    const uintptr_t avail = (hi - sp) / 4;
    const uint32_t n = avail < kProfStackDwords ? static_cast<uint32_t>(avail) : kProfStackDwords;
    std::memcpy(s.stack, reinterpret_cast<const void*>(sp), n * sizeof(uint32_t));
    s.nStack = static_cast<uint8_t>(n);
}

DWORD WINAPI sampler_proc(LPVOID param) {
    auto* p = static_cast<SamplingProfiler::Impl*>(param);
    uint32_t consecutive = 0;
    bool armed = false;
    while (!p->stop.load(std::memory_order_acquire)) {
        const ProfMode mode = p->currentMode();
        Sleep(prof_sleep_ms(mode, armed, p->sampleMs.load(std::memory_order_relaxed),
                            p->backoff.load(std::memory_order_relaxed)));
        if (p->stop.load(std::memory_order_acquire)) break;
        const int64_t t0 = p->nowNs();
        if (mode == ProfMode::Hitch) {
            // Normal frames end here: one atomic load and a clock read, the main thread untouched.
            armed = hitch_should_sample(p->frameStartNs.load(std::memory_order_acquire), t0,
                                        p->armNs.load(std::memory_order_relaxed));
            if (!armed) continue;
        }
        ProfSample s;
        CONTEXT ctx;
        std::memset(&ctx, 0, sizeof ctx);
        ctx.ContextFlags = CONTEXT_CONTROL | CONTEXT_INTEGER;
        if (SuspendThread(p->mainThread) == static_cast<DWORD>(-1)) {
            if (p->fail(consecutive)) break;
            continue;
        }
        // ---- main thread suspended: no allocation, no logging, no locks until ResumeThread ----
        const BOOL got = GetThreadContext(p->mainThread, &ctx);
        if (got) {
            s.eip = ctx.Eip;
            if (p->paceWait.load(std::memory_order_relaxed)) s.flags = ProfSample::kPaceWait;
            copy_stack(p->mainTib, ctx.Esp, s);
        }
        ResumeThread(p->mainThread);
        // ---- main thread running again ----
        const int64_t t1 = p->nowNs();
        if (!got) {
            if (p->fail(consecutive)) break;
            continue;
        }
        consecutive = 0;
        const int64_t d = t1 > t0 ? t1 - t0 : 0;
        s.tNs = t0;
        s.suspendNs = d > int64_t{0xFFFFFFFF} ? 0xFFFFFFFFu : static_cast<uint32_t>(d);
        p->samples.fetch_add(1, std::memory_order_relaxed);
        p->suspendSumNs.fetch_add(static_cast<uint64_t>(d), std::memory_order_relaxed);
        uint64_t prevMax = p->suspendMaxNs.load(std::memory_order_relaxed);
        while (static_cast<uint64_t>(d) > prevMax &&
               !p->suspendMaxNs.compare_exchange_weak(prevMax, static_cast<uint64_t>(d), std::memory_order_relaxed)) {
        }
        if (d > kProfBackoffSuspendNs) p->backoff.store(true, std::memory_order_relaxed);
        p->ring.push(s);
    }
    return 0;
}

}  // namespace

void SamplingProfiler::Impl::captureModules() {
    HANDLE proc = GetCurrentProcess();
    HMODULE mods[512] = {};
    DWORD needed = 0;
    std::vector<ModuleRange> out;
    if (EnumProcessModules(proc, mods, static_cast<DWORD>(sizeof mods), &needed)) {
        DWORD n = needed / static_cast<DWORD>(sizeof(HMODULE));
        if (n > 512) n = 512;
        out.reserve(n);
        for (DWORD i = 0; i < n; ++i) {
            MODULEINFO mi{};
            char name[MAX_PATH] = {};
            if (!GetModuleInformation(proc, mods[i], &mi, static_cast<DWORD>(sizeof mi))) continue;
            if (!GetModuleBaseNameA(proc, mods[i], name, MAX_PATH)) continue;
            ModuleRange r{addr32(mi.lpBaseOfDll), mi.SizeOfImage, module_display_name(name), 0, 0};
            if (!pe_code_range(mods[i], false, r.codeBegin, r.codeEnd)) r.codeBegin = r.codeEnd = 0;
            out.push_back(std::move(r));
        }
    }
    HMODULE exe = GetModuleHandleA(nullptr);
    const uint32_t exeBase = addr32(exe);
    uint32_t textBegin = 0, textEnd = 0;
    if (!pe_code_range(exe, true, textBegin, textEnd)) {
        textBegin = exeBase;  // no readable .text: the whole image
        textEnd = exeBase;
        for (const ModuleRange& m : out)
            if (m.base == exeBase) textEnd = exeBase + m.size;
    }
    for (ModuleRange& m : out)  // ModuleMap::set fills the exe's code from .text
        if (m.base == exeBase) m.codeBegin = m.codeEnd = 0;
    modules.set(std::move(out), exeBase, textBegin, textEnd);
}

const char* SamplingProfiler::Impl::start() {
    if (zombie) {  // the ring is single-producer
        logger.info("prof: the previous sampler thread never stopped; not starting another");
        return "profiler failed to start";
    }
    HANDLE self = nullptr;
    if (!DuplicateHandle(GetCurrentProcess(), GetCurrentThread(), GetCurrentProcess(), &self,
                         THREAD_SUSPEND_RESUME | THREAD_GET_CONTEXT | THREAD_QUERY_INFORMATION, FALSE, 0)) {
        logger.info("prof: DuplicateHandle(main thread) failed (%lu); profiler stays off", GetLastError());
        return "profiler failed to start";
    }
    mainThread = self;
    mainTib = reinterpret_cast<const NT_TIB*>(NtCurrentTeb());
    captureModules();
    refreshCooldown = kModuleRefreshWindows;
    ring.clear();
    ring.resetDropped();
    stop.store(false, std::memory_order_relaxed);
    failed.store(false, std::memory_order_relaxed);
    paceWait.store(false, std::memory_order_relaxed);
    backoff.store(false, std::memory_order_relaxed);
    frameStartNs.store(0, std::memory_order_relaxed);
    samples.store(0, std::memory_order_relaxed);
    failures.store(0, std::memory_order_relaxed);
    suspendSumNs.store(0, std::memory_order_relaxed);
    suspendMaxNs.store(0, std::memory_order_relaxed);
    resetWindow();
    lastFrameNs = 0;
    backoffLogged = false;
    timeBeginPeriod(1);
    thread = CreateThread(nullptr, 0, sampler_proc, this, 0, nullptr);
    if (!thread) {
        logger.info("prof: CreateThread failed (%lu); profiler stays off", GetLastError());
        timeEndPeriod(1);
        CloseHandle(mainThread);
        mainThread = nullptr;
        return "profiler failed to start";
    }
    SetThreadPriority(thread, THREAD_PRIORITY_HIGHEST);
    on = true;
    if (currentMode() == ProfMode::Hitch)
        logger.info("prof: on, hitch mode (arm %gms, every %ums, threshold %gms; %zu modules, exe .text 0x%08X-0x%08X)",
                    armMs, static_cast<unsigned>(sampleMs.load(std::memory_order_relaxed)), thresholdMs,
                    modules.size(), static_cast<unsigned>(modules.textBegin()), static_cast<unsigned>(modules.textEnd()));
    else
        logger.info("prof: on, continuous mode (every %ums, threshold %gms; %zu modules, exe .text 0x%08X-0x%08X)",
                    static_cast<unsigned>(kProfContinuousMs), thresholdMs, modules.size(),
                    static_cast<unsigned>(modules.textBegin()), static_cast<unsigned>(modules.textEnd()));
    return nullptr;
}

void SamplingProfiler::Impl::stopSampler() {
    if (!thread) {
        on = false;
        return;
    }
    stop.store(true, std::memory_order_release);
    // The sampler resumes the main thread before every check of `stop`, so this wait cannot deadlock.
    const bool exited = WaitForSingleObject(thread, 2000) == WAIT_OBJECT_0;
    CloseHandle(thread);
    thread = nullptr;
    if (exited) {
        CloseHandle(mainThread);
        mainThread = nullptr;
    } else {
        // Still running: keep its main-thread handle open (leaked) so it never suspends a reused handle.
        zombie = true;
        logger.info("prof: sampler thread did not stop within 2 s; left to exit on its own");
    }
    timeEndPeriod(1);
    on = false;
}

SamplingProfiler::SamplingProfiler(Logger& log) : impl_(std::make_unique<Impl>(log)) {}
SamplingProfiler::~SamplingProfiler() = default;

void SamplingProfiler::init(double thresholdMs, double armMs, uint32_t sampleMs, bool continuous, int64_t qpcFreq) {
    Impl& p = *impl_;
    p.freq = qpcFreq;
    if (valid_profile_threshold(thresholdMs)) p.thresholdMs = thresholdMs;
    if (valid_profile_arm(armMs)) {
        p.armMs = armMs;
        p.armNs.store(std::llround(armMs * 1e6), std::memory_order_relaxed);
    }
    if (valid_profile_sample(static_cast<double>(sampleMs))) p.sampleMs.store(sampleMs, std::memory_order_relaxed);
    p.mode.store(static_cast<uint8_t>(continuous ? ProfMode::Continuous : ProfMode::Hitch), std::memory_order_relaxed);
}

bool SamplingProfiler::on() const { return impl_->on; }

const char* SamplingProfiler::configure(const ProfilerChange& c) {
    Impl& p = *impl_;
    if (c.mode && *c.mode != p.currentMode()) {
        if (p.on) flushWindow("mode change");  // no window mixes the two modes
        p.mode.store(static_cast<uint8_t>(*c.mode), std::memory_order_relaxed);
        if (p.on) p.logger.info("prof: mode %s", prof_mode_name(*c.mode));
    }
    if (c.thresholdMs && *c.thresholdMs != p.thresholdMs) {
        p.thresholdMs = *c.thresholdMs;
        if (p.on) p.logger.info("prof: threshold %gms", p.thresholdMs);
    }
    if (c.armMs && *c.armMs != p.armMs) {
        p.armMs = *c.armMs;
        p.armNs.store(std::llround(p.armMs * 1e6), std::memory_order_relaxed);
        if (p.on) p.logger.info("prof: arm %gms", p.armMs);
    }
    if (c.sampleMs && *c.sampleMs != p.sampleMs.load(std::memory_order_relaxed)) {
        p.sampleMs.store(*c.sampleMs, std::memory_order_relaxed);
        if (p.on) p.logger.info("prof: sample every %ums", static_cast<unsigned>(*c.sampleMs));
    }
    if (!c.on) return nullptr;
    if (*c.on && !p.on) return p.start();
    if (!*c.on && p.on) {
        flushWindow("off");
        p.stopSampler();
        p.logger.info("prof: off (samples=%llu failures=%llu)",
                      static_cast<unsigned long long>(p.samples.load(std::memory_order_relaxed)),
                      static_cast<unsigned long long>(p.failures.load(std::memory_order_relaxed)));
    }
    return nullptr;
}

ProfilerStatus SamplingProfiler::status() const {
    const Impl& p = *impl_;
    ProfilerStatus s;
    s.on = p.on;
    s.mode = p.currentMode();
    s.thresholdMs = p.thresholdMs;
    s.armMs = p.armMs;
    s.sampleMs = p.sampleMs.load(std::memory_order_relaxed);
    s.samples = p.samples.load(std::memory_order_relaxed);
    s.avgSuspendUs = s.samples ? p.suspendSumNs.load(std::memory_order_relaxed) / s.samples / 1000 : 0;
    s.maxSuspendUs = p.suspendMaxNs.load(std::memory_order_relaxed) / 1000;
    s.failures = p.failures.load(std::memory_order_relaxed);
    s.intervalMs = p.intervalMs();
    s.dropped = p.ring.dropped();
    return s;
}

void SamplingProfiler::setPaceWait(bool waiting) { impl_->paceWait.store(waiting, std::memory_order_relaxed); }

void SamplingProfiler::onFrame(int64_t nowNs, uint64_t paceUs, uint64_t pluginUs, const char* (*location)()) {
    Impl& p = *impl_;
    if (!p.on) return;
    // First: the new frame starts now. Hitch mode arms on this, so publish it before anything else.
    p.frameStartNs.store(nowNs, std::memory_order_release);
    if (p.failed.load(std::memory_order_acquire)) {
        p.logger.info("prof: SuspendThread/GetThreadContext failed %u times in a row (%llu in all); profiler off",
                      static_cast<unsigned>(Impl::kMaxConsecutiveFailures),
                      static_cast<unsigned long long>(p.failures.load(std::memory_order_relaxed)));
        flushWindow("failed");
        p.stopSampler();
        return;
    }
    if (!p.backoffLogged && p.backoff.load(std::memory_order_relaxed)) {
        p.backoffLogged = true;
        p.logger.info("prof: a suspend took over 2 ms (max %lluus); sampling every %ums or slower from now on",
                      static_cast<unsigned long long>(p.suspendMaxNs.load(std::memory_order_relaxed) / 1000),
                      static_cast<unsigned>(kProfBackoffMs));
    }
    if (p.lastFrameNs == 0) {  // first frame after turning on: nothing complete to attribute yet
        p.ring.clear();
        p.lastFrameNs = nowNs;
        return;
    }
    const int64_t start = p.lastFrameNs;
    p.lastFrameNs = nowNs;
    const uint64_t frameUs = nowNs > start ? static_cast<uint64_t>(nowNs - start) / 1000 : 0;
    const bool slow = static_cast<double>(frameUs) >= p.thresholdMs * 1000.0;
    if (slow) p.frame.reset();
    while (const ProfSample* s = p.ring.front()) {
        if (s->tNs >= nowNs) break;  // taken in the frame that starts now
        if (s->tNs >= start) {
            if (s->flags & ProfSample::kPaceWait)
                ++p.paceWaitSamples;
            else
                (slow ? p.frame : p.normal).add(*s, p.modules, slow);
        }
        p.ring.pop();
    }
    if (!slow) {
        ++p.normalFrames;
        return;
    }
    ++p.slowFrames;
    if (p.frame.samples() > 0) ++p.sampledSlowFrames;
    p.slow.merge(p.frame);
    // Hitch mode only samples past ArmMs: a slow frame that ended before arming has nothing to show.
    if (p.frame.samples() == 0 && p.currentMode() == ProfMode::Hitch) return;
    if (!p.budget.take(frameUs)) return;
    ProfFrameInfo f;
    f.frameUs = frameUs;
    f.paceUs = paceUs;
    f.pluginUs = pluginUs;
    f.cell = location ? location() : nullptr;  // a game read, so only for a line that is written
    p.logger.info("%s", prof_frame_line(f, p.frame, p.modules).c_str());
}

void SamplingProfiler::flushWindow(const char* reason) {
    Impl& p = *impl_;
    if (!p.on || p.normalFrames + p.slowFrames == 0) return;  // e.g. "exit" right after "menu"
    const uint64_t n = p.samples.load(std::memory_order_relaxed);
    char health[224];
    std::snprintf(health, sizeof health,
                  " | sampler %llu samples, avgSusp=%lluus maxSusp=%lluus failures=%llu ringDropped=%u paceWait=%llu%s",
                  static_cast<unsigned long long>(n),
                  static_cast<unsigned long long>(n ? p.suspendSumNs.load(std::memory_order_relaxed) / n / 1000 : 0),
                  static_cast<unsigned long long>(p.suspendMaxNs.load(std::memory_order_relaxed) / 1000),
                  static_cast<unsigned long long>(p.failures.load(std::memory_order_relaxed)), p.ring.dropped(),
                  static_cast<unsigned long long>(p.paceWaitSamples),
                  p.backoff.load(std::memory_order_relaxed) ? " backoff" : "");
    const bool hitch = p.currentMode() == ProfMode::Hitch;
    if (hitch)
        p.logger.info("%s%s",
                      prof_hitch_line(reason, p.armMs, p.intervalMs(), p.normalFrames + p.slowFrames, p.slowFrames,
                                      p.thresholdMs, p.sampledSlowFrames)
                          .c_str(),
                      health);
    else
        p.logger.info("%s%s", prof_normal_line(reason, p.normalFrames, p.normal, p.modules).c_str(), health);
    if (p.slowFrames > 0 && (!hitch || p.slow.samples() > 0))
        p.logger.info("%s", prof_slow_line(reason, p.slowFrames, p.thresholdMs, p.budget, p.slow, p.modules).c_str());
    // Samples in no known module (not the trampoline): maybe a DLL loaded after the profiler started.
    if (p.refreshCooldown > 0) --p.refreshCooldown;
    if (p.refreshCooldown == 0 && p.normal.unknown() + p.slow.unknown() > 0) {
        p.captureModules();
        p.refreshCooldown = Impl::kModuleRefreshWindows;
    }
    p.resetWindow();
}

void SamplingProfiler::shutdown() {
    if (!impl_->on) return;
    flushWindow("exit");
    impl_->stopSampler();
}

}  // namespace ttwds::game
