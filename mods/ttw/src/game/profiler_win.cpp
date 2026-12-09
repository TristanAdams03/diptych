// Windows glue of the sampling slow-frame profiler (see game/profiler.h for the design).
//
// The sampler thread: Sleep(interval) -> SuspendThread(main) -> GetThreadContext -> copy up to 16
// stack dwords -> ResumeThread -> push into the ring. Between SuspendThread and ResumeThread it only
// calls GetThreadContext, reads two atomics and memcpys from the main thread's own stack: no heap,
// no logging, no locks (the main thread may be holding the heap or loader lock). The stack copy
// is bounds-checked against the main thread's live TIB (StackLimit..StackBase), so it can never
// fault and never needs SEH.
#include <windows.h>
#include <mmsystem.h>  // timeBeginPeriod: 1 ms Sleep granularity for the sampler on Windows
#include <psapi.h>

#include <atomic>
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
    static constexpr uint32_t kRingSize = 2048;              // ~2 s of samples at 1 kHz
    static constexpr uint32_t kFastIntervalMs = 1;
    static constexpr uint32_t kSlowIntervalMs = 4;
    static constexpr int64_t kBackoffSuspendNs = 2000000;    // a suspend window over 2 ms -> sample every 4 ms
    static constexpr uint32_t kMaxConsecutiveFailures = 50;  // then the sampler gives up (main logs once)

    explicit Impl(Logger& l) : logger(l) {}

    Logger& logger;
    int64_t freq = 0;
    double thresholdMs = 20.0;
    bool on = false;

    // ---- shared with the sampler thread ----
    SpscRing<ProfSample, kRingSize> ring;
    std::atomic<bool> stop{false};
    std::atomic<bool> failed{false};
    std::atomic<bool> paceWait{false};
    std::atomic<uint32_t> intervalMs{kFastIntervalMs};
    std::atomic<uint64_t> samples{0}, failures{0}, suspendSumNs{0}, suspendMaxNs{0};
    HANDLE mainThread = nullptr;
    const NT_TIB* mainTib = nullptr;

    // ---- main thread only ----
    HANDLE thread = nullptr;
    ModuleMap modules;
    int64_t lastFrameNs = 0;
    ProfAggregate frame, normal, slow;
    uint64_t normalFrames = 0, slowFrames = 0, paceWaitSamples = 0;
    ProfLineBudget budget;
    bool backoffLogged = false;
    bool zombie = false;  // a sampler that did not stop in time may still push: never start a second one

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
        normalFrames = slowFrames = paceWaitSamples = 0;
        budget.reset();
    }
};

namespace {

uint32_t addr32(const void* p) { return static_cast<uint32_t>(reinterpret_cast<uintptr_t>(p)); }

// FalloutNV.exe's .text from its in-memory PE headers; false if they don't look like a PE image.
bool exe_text_range(HMODULE exe, uint32_t& begin, uint32_t& end) {
    if (!exe) return false;
    const auto* base = reinterpret_cast<const unsigned char*>(exe);
    const auto* dos = reinterpret_cast<const IMAGE_DOS_HEADER*>(base);
    if (dos->e_magic != IMAGE_DOS_SIGNATURE || dos->e_lfanew <= 0) return false;
    const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS32*>(base + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE) return false;
    const auto* sec = reinterpret_cast<const IMAGE_SECTION_HEADER*>(
        reinterpret_cast<const unsigned char*>(&nt->OptionalHeader) + nt->FileHeader.SizeOfOptionalHeader);
    for (WORD i = 0; i < nt->FileHeader.NumberOfSections; ++i) {
        if (std::memcmp(sec[i].Name, ".text", 6) != 0) continue;  // 8-byte name, NUL-padded
        begin = addr32(base) + sec[i].VirtualAddress;
        end = begin + sec[i].Misc.VirtualSize;
        return true;
    }
    return false;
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
    while (!p->stop.load(std::memory_order_acquire)) {
        Sleep(p->intervalMs.load(std::memory_order_relaxed));
        if (p->stop.load(std::memory_order_acquire)) break;
        ProfSample s;
        CONTEXT ctx;
        std::memset(&ctx, 0, sizeof ctx);
        ctx.ContextFlags = CONTEXT_CONTROL | CONTEXT_INTEGER;
        const int64_t t0 = p->nowNs();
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
        if (d > SamplingProfiler::Impl::kBackoffSuspendNs)
            p->intervalMs.store(SamplingProfiler::Impl::kSlowIntervalMs, std::memory_order_relaxed);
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
            out.push_back(ModuleRange{addr32(mi.lpBaseOfDll), mi.SizeOfImage, module_display_name(name)});
        }
    }
    HMODULE exe = GetModuleHandleA(nullptr);
    const uint32_t exeBase = addr32(exe);
    uint32_t textBegin = 0, textEnd = 0;
    if (!exe_text_range(exe, textBegin, textEnd)) {
        textBegin = exeBase;  // no readable .text: the whole image
        textEnd = exeBase;
        for (const ModuleRange& m : out)
            if (m.base == exeBase) textEnd = exeBase + m.size;
    }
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
    ring.clear();
    ring.resetDropped();
    stop.store(false, std::memory_order_relaxed);
    failed.store(false, std::memory_order_relaxed);
    paceWait.store(false, std::memory_order_relaxed);
    intervalMs.store(kFastIntervalMs, std::memory_order_relaxed);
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
    logger.info("prof: on (threshold %gms, sampling every %ums, %zu modules, exe .text 0x%08X-0x%08X)", thresholdMs,
             static_cast<unsigned>(kFastIntervalMs), modules.size(), static_cast<unsigned>(modules.textBegin()),
             static_cast<unsigned>(modules.textEnd()));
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

void SamplingProfiler::init(double thresholdMs, int64_t qpcFreq) {
    if (valid_profile_threshold(thresholdMs)) impl_->thresholdMs = thresholdMs;
    impl_->freq = qpcFreq;
}

bool SamplingProfiler::on() const { return impl_->on; }

const char* SamplingProfiler::configure(std::optional<bool> turnOn, std::optional<double> newThresholdMs) {
    Impl& p = *impl_;
    if (newThresholdMs) {
        if (!valid_profile_threshold(*newThresholdMs)) return "bad threshold";
        if (*newThresholdMs != p.thresholdMs) {
            p.thresholdMs = *newThresholdMs;
            if (p.on) p.logger.info("prof: threshold %gms", p.thresholdMs);
        }
    }
    if (!turnOn) return nullptr;
    if (*turnOn && !p.on) return p.start();
    if (!*turnOn && p.on) {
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
    s.thresholdMs = p.thresholdMs;
    s.samples = p.samples.load(std::memory_order_relaxed);
    s.avgSuspendUs = s.samples ? p.suspendSumNs.load(std::memory_order_relaxed) / s.samples / 1000 : 0;
    s.maxSuspendUs = p.suspendMaxNs.load(std::memory_order_relaxed) / 1000;
    s.failures = p.failures.load(std::memory_order_relaxed);
    s.intervalMs = p.intervalMs.load(std::memory_order_relaxed);
    s.dropped = p.ring.dropped();
    return s;
}

void SamplingProfiler::setPaceWait(bool waiting) { impl_->paceWait.store(waiting, std::memory_order_relaxed); }

void SamplingProfiler::onFrame(int64_t nowNs) {
    Impl& p = *impl_;
    if (!p.on) return;
    if (p.failed.load(std::memory_order_acquire)) {
        p.logger.info("prof: SuspendThread/GetThreadContext failed %u times in a row (%llu in all); profiler off",
                   static_cast<unsigned>(Impl::kMaxConsecutiveFailures),
                   static_cast<unsigned long long>(p.failures.load(std::memory_order_relaxed)));
        flushWindow("failed");
        p.stopSampler();
        return;
    }
    if (!p.backoffLogged && p.intervalMs.load(std::memory_order_relaxed) == Impl::kSlowIntervalMs) {
        p.backoffLogged = true;
        p.logger.info("prof: a suspend took over 2 ms (max %lluus); sampling every %ums from now on",
                   static_cast<unsigned long long>(p.suspendMaxNs.load(std::memory_order_relaxed) / 1000),
                   static_cast<unsigned>(Impl::kSlowIntervalMs));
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
    p.slow.merge(p.frame);
    if (p.budget.take(frameUs)) p.logger.info("%s", prof_frame_line(frameUs, p.frame, p.modules).c_str());
}

void SamplingProfiler::flushWindow(const char* reason) {
    Impl& p = *impl_;
    if (!p.on || p.normalFrames + p.slowFrames == 0) return;  // e.g. "exit" right after "menu"
    char health[192];
    std::snprintf(health, sizeof health,
                  " | sampler every %ums, %llu samples, maxSusp=%lluus failures=%llu ringDropped=%u paceWait=%llu",
                  static_cast<unsigned>(p.intervalMs.load(std::memory_order_relaxed)),
                  static_cast<unsigned long long>(p.samples.load(std::memory_order_relaxed)),
                  static_cast<unsigned long long>(p.suspendMaxNs.load(std::memory_order_relaxed) / 1000),
                  static_cast<unsigned long long>(p.failures.load(std::memory_order_relaxed)), p.ring.dropped(),
                  static_cast<unsigned long long>(p.paceWaitSamples));
    p.logger.info("%s%s", prof_normal_line(reason, p.normalFrames, p.normal, p.modules).c_str(), health);
    if (p.slowFrames > 0)
        p.logger.info("%s", prof_slow_line(reason, p.slowFrames, p.thresholdMs, p.budget, p.slow, p.modules).c_str());
    // Samples in no known module: a DLL loaded after the profiler started. Re-read the module list.
    if (p.normal.unknown() + p.slow.unknown() > 0) p.captureModules();
    p.resetWindow();
}

void SamplingProfiler::shutdown() {
    if (!impl_->on) return;
    flushWindow("exit");
    impl_->stopSampler();
}

}  // namespace ttwds::game
