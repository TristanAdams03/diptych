// Windows glue of the fast QueryPerformanceCounter (see game/fastclock.h and fastclock_win.h).
#include <windows.h>
#include <intrin.h>

#include <atomic>
#include <cstdio>
#include <cstring>

#include "game/fastclock_win.h"
#include "game/log.h"

#ifndef IMAGE_FILE_MACHINE_ARM64
#define IMAGE_FILE_MACHINE_ARM64 0xAA64
#endif

namespace ttwds::game {

namespace {

using NtQpcFn = LONG(NTAPI*)(LARGE_INTEGER*, LARGE_INTEGER*);
using TimeGetTimeFn = DWORD(WINAPI*)();

// The params in force. A reader loads the pointer once; the slots rotate, so a slot is only
// rewritten kSlots steering periods (16 s) after it stopped being current. Writers (the worker's
// steering, the main thread's live toggles) hold g_lock.
constexpr unsigned kSlots = 8;
ClockParams g_slots[kSlots];
unsigned g_nextSlot = 0;
std::atomic<const ClockParams*> g_cur{nullptr};
SRWLOCK g_lock = SRWLOCK_INIT;
ClockSteer g_steer;  // under g_lock once the worker's setup is done

NtQpcFn g_real = nullptr;   // trampoline: a private copy of the original stub (the real syscall)
uint8_t* g_stub = nullptr;  // ntdll!NtQueryPerformanceCounter
uint64_t g_orig8 = 0, g_hook8 = 0;
std::atomic<bool> g_hooked{false};
bool g_started = false;
AutoMode g_tgtMode = AutoMode::Auto;  // [Clock] FastTimeGetTime
bool g_jitHost = false;               // ARM64 host: FEX / Box64 run the x86 code

uint8_t* g_tgt = nullptr;  // winmm!timeGetTime
uint64_t g_tgtOrig8 = 0, g_tgtHook8 = 0;
std::atomic<bool> g_tgtHooked{false};

// Live toggles (spike.setTweak) need the worker's setup finished: calibrated, the QPC hook
// checked once (g_qpcReady), timeGetTime identified (g_tgtReady). The notes say why not.
std::atomic<bool> g_setupDone{false};
bool g_qpcReady = false, g_tgtReady = false;
std::atomic<const char*> g_qpcNote{"not started"};
std::atomic<const char*> g_tgtNote{"needs fastQpc"};

// Approximate call counts: a plain load and store, no lock prefix on the hot paths (lost updates
// between threads only make the rates a little low).
std::atomic<uint32_t> g_calls{0}, g_tgtCalls{0};
// Steering statistics: the worker adds, the main thread reads and resets with the perf window.
std::atomic<uint64_t> g_steps{0}, g_errAbsSumNs{0}, g_errMaxNs{0}, g_resyncs{0};
struct WindowStart {
    uint32_t calls = 0, tgtCalls = 0;
    uint64_t steps = 0, errAbsSumNs = 0, resyncs = 0;
} g_window;  // main thread only

struct Locked {
    Locked() { AcquireSRWLockExclusive(&g_lock); }
    ~Locked() { ReleaseSRWLockExclusive(&g_lock); }
    Locked(const Locked&) = delete;
    Locked& operator=(const Locked&) = delete;
};

inline void bump(std::atomic<uint32_t>& c) { c.store(c.load(std::memory_order_relaxed) + 1, std::memory_order_relaxed); }

// The fast clock now. The params pointer is read again after the TSC: if a writer re-anchored
// in between (or this thread was preempted across a re-anchor), read again, so every value comes
// from the params in force at its TSC instant and time never goes back (game/fastclock.h).
// Before calibration (never once hooked) it is the real syscall.
int64_t fast_qpc_value() {
    for (;;) {
        const ClockParams* p = g_cur.load(std::memory_order_acquire);
        if (!p) {
            LARGE_INTEGER q{};
            g_real(&q, nullptr);
            return q.QuadPart;
        }
        std::atomic_signal_fence(std::memory_order_seq_cst);
        const uint64_t tsc = __rdtsc();
        std::atomic_signal_fence(std::memory_order_seq_cst);
        if (g_cur.load(std::memory_order_acquire) == p) return clock_eval(*p, tsc);
    }
}

// The NtQueryPerformanceCounter hook. Same contract as the stub it replaces (NTAPI, two pointers,
// ret 8); odd calls (no counter, not calibrated yet) go to the real syscall so they stay exact.
LONG NTAPI fast_nt_qpc(LARGE_INTEGER* counter, LARGE_INTEGER* frequency) {
    if (!counter || !g_cur.load(std::memory_order_acquire)) return g_real(counter, frequency);
    counter->QuadPart = fast_qpc_value();
    if (frequency) frequency->QuadPart = kQpcHz;
    bump(g_calls);
    return 0;  // STATUS_SUCCESS
}

// The timeGetTime hook: Wine's (DWORD)(qpc * 1000 / 10^7) from the fast clock, exactly
// (game/fastclock.h qpc_to_tgt_ms), without QPF, the 64-bit multiply or __aulldiv.
DWORD WINAPI fast_time_get_time() {
    const DWORD ms = qpc_to_tgt_ms(fast_qpc_value());
    bump(g_tgtCalls);
    return ms;
}

ClockSample read_real() {
    LARGE_INTEGER q{};
    const uint64_t before = __rdtsc();
    const LONG status = g_real(&q, nullptr);
    const uint64_t after = __rdtsc();
    if (status != 0) return ClockSample{};
    return clock_bracket(before, q.QuadPart, after);
}

void publish(const ClockParams& p) {
    ClockParams& slot = g_slots[g_nextSlot++ % kSlots];
    slot = p;
    g_cur.store(&slot, std::memory_order_release);
}

// Mean cost of one call in ns, timed with the TSC (slope: QPC ticks per TSC tick).
double bench_qpc_ns(NtQpcFn fn, int n, double slope) {
    LARGE_INTEGER q{};
    const uint64_t a = __rdtsc();
    for (int i = 0; i < n; ++i) fn(&q, nullptr);
    const uint64_t b = __rdtsc();
    return static_cast<double>(b - a) * slope * 100.0 / n;
}

double bench_tgt_ns(TimeGetTimeFn fn, int n, double slope) {
    volatile DWORD sink = 0;
    const uint64_t a = __rdtsc();
    for (int i = 0; i < n; ++i) sink = fn();
    const uint64_t b = __rdtsc();
    (void)sink;
    return static_cast<double>(b - a) * slope * 100.0 / n;
}

// One atomic 8-byte compare-and-swap over a function's first instruction(s).
bool swap8(uint8_t* at, uint64_t expect, uint64_t value) {
    DWORD old = 0;
    if (!VirtualProtect(at, 8, PAGE_EXECUTE_READWRITE, &old)) return false;
    const LONG64 got = _InterlockedCompareExchange64(reinterpret_cast<volatile LONG64*>(at),
                                                     static_cast<LONG64>(value), static_cast<LONG64>(expect));
    DWORD restored = 0;
    VirtualProtect(at, 8, old, &restored);
    FlushInstructionCache(GetCurrentProcess(), at, 8);
    return static_cast<uint64_t>(got) == expect;
}

void hex_bytes(const uint8_t* b, size_t n, char* out, size_t outSize) {
    size_t o = 0;
    for (size_t i = 0; i < n && o + 4 <= outSize; ++i) o += static_cast<size_t>(std::snprintf(out + o, outSize - o, "%02x ", b[i]));
}

// An ARM64 host (FEX / Box64 answer RDTSC from the global generic timer) or an invariant TSC.
bool tsc_trustworthy(const char*& why) {
    if (g_jitHost) {
        why = "ARM64 host";
        return true;
    }
    int r[4] = {};
    __cpuid(r, static_cast<int>(0x80000000u));
    if (static_cast<unsigned>(r[0]) >= 0x80000007u) {
        __cpuid(r, static_cast<int>(0x80000007u));
        if (r[3] & (1 << 8)) {
            why = "invariant TSC";
            return true;
        }
    }
    why = "neither an ARM64 host nor an invariant TSC";
    return false;
}

int64_t real_qpc() {
    LARGE_INTEGER q{};
    return g_real(&q, nullptr) == 0 ? q.QuadPart : -1;
}

// The QPC hook answers through kernel32 and lies within 1 ms of the real clock read right before
// and right after it (game/tweaks.h hook_ticks_ok: a bracket, so a preempted check still passes).
// Up to kHookCheckTries attempts. diffTicks: the last attempt's hooked minus real-after.
bool qpc_hook_answers(int64_t& diffTicks) {
    for (int attempt = 0; attempt < kHookCheckTries; ++attempt) {
        const uint32_t callsBefore = g_calls.load(std::memory_order_relaxed);
        const int64_t before = real_qpc();
        LARGE_INTEGER viaHook{};
        QueryPerformanceCounter(&viaHook);
        const int64_t after = real_qpc();
        const bool answered = g_calls.load(std::memory_order_relaxed) != callsBefore;
        diffTicks = viaHook.QuadPart - after;
        if (answered && before >= 0 && hook_ticks_ok(before, viaHook.QuadPart, after, kResyncTicks)) return true;
    }
    return false;
}

// timeGetTime: swap the jmp in and check a call through the export reaches the hook and lies
// within 1 ms of floor(real QPC / 10^4) read right before and right after it (up to
// kHookCheckTries attempts); unhooks again on failure. nullptr on success.
const char* install_tgt(Logger& log) {
    if (!swap8(g_tgt, g_tgtOrig8, g_tgtHook8)) return "fastTgt: timeGetTime changed under us (another hook?)";
    bool answered = false, ok = false;
    int32_t diff = 0;
    for (int attempt = 0; attempt < kHookCheckTries && !ok; ++attempt) {
        const uint32_t callsBefore = g_tgtCalls.load(std::memory_order_relaxed);
        const DWORD beforeMs = qpc_to_tgt_ms(real_qpc());
        const DWORD viaHook = reinterpret_cast<TimeGetTimeFn>(g_tgt)();
        const DWORD afterMs = qpc_to_tgt_ms(real_qpc());
        answered = g_tgtCalls.load(std::memory_order_relaxed) != callsBefore;
        diff = static_cast<int32_t>(viaHook - afterMs);
        ok = answered && hook_ms_ok(beforeMs, viaHook, afterMs, 1);
    }
    if (!ok) {
        const bool restored = swap8(g_tgt, g_tgtHook8, g_tgtOrig8);
        log.info("clock: timeGetTime hook check failed %d times (answered=%d, off by %d ms); %s", kHookCheckTries,
                 answered ? 1 : 0, static_cast<int>(diff), restored ? "unhooked" : "could not unhook");
        return "fastTgt: hook check failed";
    }
    g_tgtHooked.store(true, std::memory_order_release);
    return nullptr;
}

// After the QPC hook is verified: identify winmm!timeGetTime ([Clock] FastTimeGetTime; see
// game/fastclock.h for the shape gate and why auto wants a JIT host), then hook it when wanted.
void setup_time_get_time(Logger& log, double slope) {
    HMODULE wm = GetModuleHandleA("winmm.dll");
    auto* fn = wm ? reinterpret_cast<uint8_t*>(GetProcAddress(wm, "timeGetTime")) : nullptr;
    if (!fn) {
        g_tgtNote = "winmm!timeGetTime not found";
        log.info("clock: winmm!timeGetTime not found; left alone");
        return;
    }
    char hex[3 * kTgtShapeBytes + 1] = {};
    hex_bytes(fn, kTgtShapeBytes, hex, sizeof hex);
    if (!tgt_stub_shape_ok(fn, reinterpret_cast<uintptr_t>(fn))) {
        g_tgtNote = "timeGetTime is not the Wine shape";
        log.info("clock: winmm!timeGetTime at %p is not the Wine shape (%s); left alone", static_cast<void*>(fn), hex);
        return;
    }
    LARGE_INTEGER f{};
    if (!QueryPerformanceFrequency(&f) || f.QuadPart != kQpcHz) {  // Wine's timeGetTime divides by it
        g_tgtNote = "QPC frequency is not 10 MHz";
        log.info("clock: QPC frequency %lld is not 10 MHz; timeGetTime left alone", static_cast<long long>(f.QuadPart));
        return;
    }
    const auto original = reinterpret_cast<TimeGetTimeFn>(fn);
    const double realNs = bench_tgt_ns(original, 20000, slope);  // Wine's, already over the fast QPC
    const double fastNs = bench_tgt_ns(&fast_time_get_time, 20000, slope);
    g_tgt = fn;
    std::memcpy(&g_tgtOrig8, fn, 8);
    g_tgtHook8 = jmp_patch_bytes(g_tgtOrig8, reinterpret_cast<uintptr_t>(fn), reinterpret_cast<uintptr_t>(&fast_time_get_time));
    g_tgtReady = true;
    g_tgtNote = g_jitHost || g_tgtMode == AutoMode::On ? "" : "needs an ARM64 host (or [Clock] FastTimeGetTime=on)";
    if (!fast_tgt_wanted(g_tgtMode, true, g_jitHost)) {
        log.info("clock: [Clock] FastTimeGetTime=%s (ARM64 host=%d): timeGetTime left alone (Wine's %.0f ns/call, "
                 "fast would be %.0f; %s)",
                 auto_mode_name(g_tgtMode), g_jitHost ? 1 : 0, realNs, fastNs, hex);
        return;
    }
    if (install_tgt(log) == nullptr)
        log.info("clock: winmm!timeGetTime answers from the fast clock now (Wine's %.0f ns/call, fast %.0f ns/call; %s)",
                 realNs, fastNs, hex);
}

struct WorkerCtx {
    Logger* log;
};

DWORD WINAPI clock_worker(LPVOID param) {
    Logger& log = *static_cast<WorkerCtx*>(param)->log;
    const ClockSample a = clock_best_sample(7, read_real);
    Sleep(kCalibrateMs);
    const ClockSample b = clock_best_sample(7, read_real);
    ClockParams first;
    if (const char* why = g_steer.calibrate(a, b, first)) {
        g_qpcNote = "calibration failed";
        g_setupDone = true;
        log.info("clock: calibration failed (%s); QueryPerformanceCounter stays the real syscall", why);
        return 0;
    }
    const double realNs = bench_qpc_ns(g_real, 20000, g_steer.slope());
    publish(first);
    const double fastNs = bench_qpc_ns(&fast_nt_qpc, 20000, g_steer.slope());  // the hook's body, called directly

    if (!swap8(g_stub, g_orig8, g_hook8)) {
        g_cur.store(nullptr, std::memory_order_release);
        g_qpcNote = "NtQueryPerformanceCounter changed under us";
        g_setupDone = true;
        log.info("clock: NtQueryPerformanceCounter changed under us (another hook?); left alone");
        return 0;
    }
    int64_t diff = 0;
    if (!qpc_hook_answers(diff)) {
        const bool restored = swap8(g_stub, g_hook8, g_orig8);
        g_qpcNote = "hook check failed";
        g_setupDone = true;
        log.info("clock: hook check failed (off by %lld ticks); %s", static_cast<long long>(diff),
                 restored ? "unhooked" : "could not unhook");
        return 0;
    }
    g_hooked.store(true, std::memory_order_release);
    g_qpcReady = true;
    g_qpcNote = "";
    log.info("clock: NtQueryPerformanceCounter answers from RDTSC now (TSC %.3f MHz; real syscall %.0f ns/call, "
             "fast %.0f ns/call; steered every %u ms)",
             g_steer.tscMhz(), realNs, fastNs, static_cast<unsigned>(kSteerPeriodMs));
    setup_time_get_time(log, g_steer.slope());
    g_setupDone.store(true, std::memory_order_release);

    unsigned bigLogged = 0;
    for (;;) {
        Sleep(kSteerPeriodMs);
        int64_t err = 0;
        SteerAction action = SteerAction::Steer;
        {
            Locked lock;
            const ClockSample s = clock_best_sample(5, read_real);
            if (s.width == UINT64_MAX) continue;
            // Anchored at the publish instant (the TSC read right before the store).
            publish(g_steer.steer(*g_cur.load(std::memory_order_acquire), s, __rdtsc()));
            err = g_steer.lastErrTicks();
            action = g_steer.lastAction();
        }
        const uint64_t errNs = static_cast<uint64_t>(err < 0 ? -err : err) * 100;
        g_steps.fetch_add(1, std::memory_order_relaxed);
        g_errAbsSumNs.fetch_add(errNs, std::memory_order_relaxed);
        if (errNs > g_errMaxNs.load(std::memory_order_relaxed)) g_errMaxNs.store(errNs, std::memory_order_relaxed);
        if (action != SteerAction::Steer) {
            g_resyncs.fetch_add(1, std::memory_order_relaxed);
            if (bigLogged < 5) {
                ++bigLogged;
                log.info("clock: fast clock %+.3f ms off the real one (device sleep?); %s%s",
                         static_cast<double>(err) / 10000.0,
                         action == SteerAction::Resync ? "jumped forward to it" : "running 5% slow until it catches up",
                         bigLogged == 5 ? " (not logged again)" : "");
            }
        }
    }
}

}  // namespace

bool host_is_arm64() {
    using IsWow64Process2Fn = BOOL(WINAPI*)(HANDLE, USHORT*, USHORT*);
    HMODULE k = GetModuleHandleA("kernel32.dll");
    auto fn = k ? reinterpret_cast<IsWow64Process2Fn>(GetProcAddress(k, "IsWow64Process2")) : nullptr;
    USHORT process = 0, native = 0;
    return fn && fn(GetCurrentProcess(), &process, &native) && native == IMAGE_FILE_MACHINE_ARM64;
}

void FastClock::start(AutoMode mode, AutoMode timeGetTimeMode, bool underWine) {
    if (g_started) return;
    g_started = true;
    g_tgtMode = timeGetTimeMode;
    g_jitHost = host_is_arm64();
    if (!fast_qpc_wanted(mode, underWine)) {
        g_qpcNote = mode == AutoMode::Off ? "[Clock] FastQpc=off at load" : "not under Wine";
        g_setupDone = true;
        log_.info("clock: [Clock] FastQpc=%s (wine=%d): QueryPerformanceCounter and timeGetTime left alone",
                  auto_mode_name(mode), underWine ? 1 : 0);
        return;
    }
    const char* tscWhy = "";
    if (!tsc_trustworthy(tscWhy) && mode != AutoMode::On) {  // on forces it
        g_qpcNote = "TSC not trustworthy here";
        g_setupDone = true;
        log_.info("clock: FastQpc=auto but the TSC is not trustworthy here (%s); left alone (on forces it)", tscWhy);
        return;
    }
    HMODULE nt = GetModuleHandleA("ntdll.dll");
    auto* stub = nt ? reinterpret_cast<uint8_t*>(GetProcAddress(nt, "NtQueryPerformanceCounter")) : nullptr;
    if (!stub) {
        g_qpcNote = "no NtQueryPerformanceCounter export";
        g_setupDone = true;
        log_.info("clock: ntdll exports no NtQueryPerformanceCounter; left alone");
        return;
    }
    char hex[3 * 16 + 1] = {};
    hex_bytes(stub, 16, hex, sizeof hex);
    if (!qpc_stub_shape_ok(stub, reinterpret_cast<uintptr_t>(stub))) {
        g_qpcNote = "NtQueryPerformanceCounter is not the Wine stub shape";
        g_setupDone = true;
        log_.info("clock: NtQueryPerformanceCounter at %p is not the Wine stub shape (%s); left alone",
                  static_cast<void*>(stub), hex);
        return;
    }
    auto* tramp = static_cast<uint8_t*>(VirtualAlloc(nullptr, 4096, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE));
    DWORD old = 0;
    if (!tramp) {
        g_qpcNote = "VirtualAlloc failed";
        g_setupDone = true;
        log_.info("clock: VirtualAlloc failed; left alone");
        return;
    }
    std::memcpy(tramp, stub, 16);  // position-independent: call edx goes to an absolute address
    if (!VirtualProtect(tramp, 4096, PAGE_EXECUTE_READ, &old)) {
        g_qpcNote = "VirtualProtect failed";
        g_setupDone = true;
        log_.info("clock: VirtualProtect of the trampoline failed; left alone");
        return;
    }
    FlushInstructionCache(GetCurrentProcess(), tramp, 16);
    g_real = reinterpret_cast<NtQpcFn>(tramp);
    LARGE_INTEGER q{}, f{};
    if (g_real(&q, &f) != 0 || f.QuadPart != kQpcHz) {
        g_qpcNote = "QPC frequency is not 10 MHz";
        g_setupDone = true;
        log_.info("clock: QPC frequency %lld is not 10 MHz; left alone", static_cast<long long>(f.QuadPart));
        return;
    }
    // The hooks jump into this DLL: never let it be unloaded from here on.
    HMODULE self = nullptr;
    if (!GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_PIN,
                            reinterpret_cast<LPCSTR>(&fast_nt_qpc), &self)) {
        g_qpcNote = "could not pin the plugin DLL";
        g_setupDone = true;
        log_.info("clock: could not pin the plugin DLL; left alone");
        return;
    }
    g_stub = stub;
    std::memcpy(&g_orig8, stub, 8);
    g_hook8 = jmp_patch_bytes(g_orig8, reinterpret_cast<uintptr_t>(stub), reinterpret_cast<uintptr_t>(&fast_nt_qpc));
    static WorkerCtx ctx;
    ctx.log = &log_;
    g_qpcNote = "calibrating";
    HANDLE th = CreateThread(nullptr, 0, clock_worker, &ctx, 0, nullptr);
    if (!th) {
        g_qpcNote = "CreateThread failed";
        g_setupDone = true;
        log_.info("clock: CreateThread failed (%lu); left alone", GetLastError());
        return;
    }
    CloseHandle(th);
    log_.info("clock: FastQpc=%s (%s): stub %p ok (%s); calibrating for %u ms, then hooking (FastTimeGetTime=%s)",
              auto_mode_name(mode), tscWhy, static_cast<void*>(stub), hex, static_cast<unsigned>(kCalibrateMs),
              auto_mode_name(timeGetTimeMode));
}

bool FastClock::hooked() const { return g_hooked.load(std::memory_order_acquire); }

TweakState FastClock::qpcState() const {
    TweakState s;
    s.on = g_hooked.load(std::memory_order_acquire);
    s.available = g_setupDone.load(std::memory_order_acquire) && g_qpcReady;
    if (!s.available) s.note = g_qpcNote.load();
    return s;
}

TweakState FastClock::tgtState() const {
    TweakState s;
    s.on = g_tgtHooked.load(std::memory_order_acquire);
    if (!g_setupDone.load(std::memory_order_acquire)) {
        s.note = "calibrating";
    } else if (!g_tgtReady) {
        s.note = g_qpcReady ? g_tgtNote.load() : "needs fastQpc";  // timeGetTime is identified after it
    } else if (!g_jitHost && g_tgtMode != AutoMode::On) {
        s.note = g_tgtNote.load();
    } else {
        s.available = true;
        if (!g_hooked.load(std::memory_order_acquire)) s.note = "needs fastQpc on";
    }
    return s;
}

const char* FastClock::setQpc(bool on) {
    if (!g_setupDone.load(std::memory_order_acquire)) return "fastQpc: still calibrating";
    if (!g_qpcReady) return "fastQpc: not available (see status)";
    if (on == g_hooked.load(std::memory_order_acquire)) return nullptr;
    if (!on) {
        if (g_tgtHooked.load(std::memory_order_acquire))
            if (const char* e = setTgt(false)) return e;  // it reads the fast clock: off first
        bool behind = false, unhooked = false;
        {
            Locked lock;
            // Run slow until the fast clock is clearly behind the real one, then unhook: callers
            // step forward onto the real clock, never back (timeGetTime users do unsigned deltas).
            publish(g_steer.glide(*g_cur.load(std::memory_order_acquire), __rdtsc()));
            const ULONGLONG deadline = GetTickCount64() + kGlideMaxMs;
            for (;;) {
                const ClockSample s = clock_best_sample(3, read_real);
                if (s.width != UINT64_MAX &&
                    clock_eval(*g_cur.load(std::memory_order_acquire), s.tsc) - s.qpc < -kGlideMarginTicks) {
                    behind = true;
                    break;
                }
                if (GetTickCount64() > deadline) break;
                YieldProcessor();
            }
            if (behind) unhooked = swap8(g_stub, g_hook8, g_orig8);
        }  // the worker's next step steers the glide back out
        if (!behind) return "fastQpc: could not get behind the real clock; still on";
        if (!unhooked) return "fastQpc: the stub no longer holds our jmp; left alone";
        g_hooked.store(false, std::memory_order_release);
        log_.info("clock: NtQueryPerformanceCounter unhooked (real syscall again)");
        return nullptr;
    }
    {
        Locked lock;
        // Ahead of the real clock by a few ticks: callers step forward onto the fast clock.
        const ClockSample s = clock_best_sample(5, read_real);
        if (s.width == UINT64_MAX) return "fastQpc: no clean clock reading; try again";
        publish(g_steer.rehook(*g_cur.load(std::memory_order_acquire), s, __rdtsc()));
        if (!swap8(g_stub, g_orig8, g_hook8)) return "fastQpc: the stub changed under us; left alone";
    }
    int64_t diff = 0;
    if (!qpc_hook_answers(diff)) {
        const bool restored = swap8(g_stub, g_hook8, g_orig8);
        log_.info("clock: re-hook check failed (off by %lld ticks); %s", static_cast<long long>(diff),
                  restored ? "unhooked" : "could not unhook");
        return "fastQpc: hook check failed";
    }
    g_hooked.store(true, std::memory_order_release);
    log_.info("clock: NtQueryPerformanceCounter hooked again");
    return nullptr;
}

const char* FastClock::setTgt(bool on) {
    if (!g_setupDone.load(std::memory_order_acquire)) return "fastTgt: still calibrating";
    if (!g_tgtReady) return "fastTgt: not available (see status)";
    if (on == g_tgtHooked.load(std::memory_order_acquire)) return nullptr;
    if (!on) {
        // Wine's timeGetTime over the (hooked) fast QPC returns the same value: no glide needed.
        if (!swap8(g_tgt, g_tgtHook8, g_tgtOrig8)) return "fastTgt: timeGetTime no longer holds our jmp; left alone";
        g_tgtHooked.store(false, std::memory_order_release);
        log_.info("clock: winmm!timeGetTime unhooked (Wine's again)");
        return nullptr;
    }
    if (!g_hooked.load(std::memory_order_acquire)) return "fastTgt needs fastQpc on";
    if (!g_jitHost && g_tgtMode != AutoMode::On) return "fastTgt: needs an ARM64 host (or [Clock] FastTimeGetTime=on)";
    if (const char* e = install_tgt(log_)) return e;
    log_.info("clock: winmm!timeGetTime hooked again");
    return nullptr;
}

std::string FastClock::windowSummary(uint64_t windowMs) const {
    ClockWindow w;
    w.windowMs = windowMs;
    w.calls = static_cast<uint32_t>(g_calls.load(std::memory_order_relaxed) - g_window.calls);
    w.tgtHooked = g_tgtHooked.load(std::memory_order_acquire);
    w.tgtCalls = static_cast<uint32_t>(g_tgtCalls.load(std::memory_order_relaxed) - g_window.tgtCalls);
    w.steps = g_steps.load(std::memory_order_relaxed) - g_window.steps;
    w.errAbsSumNs = g_errAbsSumNs.load(std::memory_order_relaxed) - g_window.errAbsSumNs;
    w.errMaxNs = g_errMaxNs.load(std::memory_order_relaxed);
    w.resyncs = g_resyncs.load(std::memory_order_relaxed) - g_window.resyncs;
    return clock_window_summary(hooked(), w);
}

void FastClock::resetWindow() {
    g_window.calls = g_calls.load(std::memory_order_relaxed);
    g_window.tgtCalls = g_tgtCalls.load(std::memory_order_relaxed);
    g_window.steps = g_steps.load(std::memory_order_relaxed);
    g_window.errAbsSumNs = g_errAbsSumNs.load(std::memory_order_relaxed);
    g_window.resyncs = g_resyncs.load(std::memory_order_relaxed);
    g_errMaxNs.store(0, std::memory_order_relaxed);
}

}  // namespace ttwds::game
