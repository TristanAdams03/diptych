// Windows glue of the live tweaks (see game/tweaks.h and tweaks_win.h). Main thread only.
#include <windows.h>
#include <intrin.h>

#include <cstring>

#include "game/fastclock_win.h"
#include "game/log.h"
#include "game/tweaks_win.h"

namespace ttwds::game {

namespace {

// The mapped image of a loaded module: base and SizeOfImage, so every read stays inside it.
struct Image {
    uint8_t* base = nullptr;
    uint32_t size = 0;
    const IMAGE_SECTION_HEADER* sections = nullptr;
    unsigned sectionCount = 0;
    bool contains(uint32_t rva, size_t n) const { return base && rva <= size && n <= size - rva; }
};

Image image_of(HMODULE m) {
    Image img;
    if (!m) return img;
    auto* b = reinterpret_cast<uint8_t*>(m);
    const auto* dos = reinterpret_cast<const IMAGE_DOS_HEADER*>(b);
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return img;
    const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS32*>(b + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE) return img;
    img.base = b;
    img.size = nt->OptionalHeader.SizeOfImage;
    img.sections = IMAGE_FIRST_SECTION(nt);
    img.sectionCount = nt->FileHeader.NumberOfSections;
    return img;
}

std::string module_path(HMODULE m) {
    char buf[MAX_PATH] = {};
    const DWORD n = GetModuleFileNameA(m, buf, MAX_PATH);
    return n ? std::string(buf, n) : std::string("?");
}

// Writes n bytes of code. Inside one aligned qword it is a single 8-byte compare-and-swap (atomic
// for any other thread); otherwise a plain copy (JIT hosts only, see game/tweaks.h).
bool write_code(uint8_t* at, const uint8_t* bytes, size_t n) {
    DWORD old = 0;
    if (!VirtualProtect(at, n, PAGE_EXECUTE_READWRITE, &old)) return false;
    const uintptr_t a = reinterpret_cast<uintptr_t>(at);
    if ((a & 7) + n <= 8) {
        auto* q = reinterpret_cast<volatile LONG64*>(a & ~static_cast<uintptr_t>(7));
        for (;;) {
            const LONG64 cur = *q;
            LONG64 next = cur;
            std::memcpy(reinterpret_cast<uint8_t*>(&next) + (a & 7), bytes, n);
            if (_InterlockedCompareExchange64(q, next, cur) == cur) break;
        }
    } else {
        std::memcpy(at, bytes, n);
    }
    DWORD restored = 0;
    VirtualProtect(at, n, old, &restored);
    FlushInstructionCache(GetCurrentProcess(), at, n);
    return true;
}

PatchSite site_state(const uint8_t* at, const uint8_t* original, const uint8_t* patched, size_t n) {
    return classify_site(at, original, patched, n);
}

}  // namespace

bool TweakControl::CodePatch::on() const {
    if (!ready || sites.empty()) return false;
    for (const Site& s : sites)
        if (site_state(s.at, s.original, s.patched, s.n) != PatchSite::Patched) return false;
    return true;
}

void TweakControl::identifyPollNop() {
    pollNop_.name = "dinputPollNop";
    for (uint32_t va : {kPollSiteKeyboard, kPollSiteMouse}) {
        Site s;
        s.at = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(va));
        s.n = kPollSiteBytes;
        std::memcpy(s.original, kPollCall, kPollSiteBytes);
        std::memcpy(s.patched, kPollNops, kPollSiteBytes);
        pollNop_.sites.push_back(s);
    }
    for (const Site& s : pollNop_.sites) {
        if (site_state(s.at, s.original, s.patched, s.n) == PatchSite::Unknown) {
            log_.info("tweak: dinputPollNop unavailable: FalloutNV.exe+%08X holds %s, not %s",
                      static_cast<unsigned>(reinterpret_cast<uintptr_t>(s.at)), hex_string(s.at, s.n).c_str(),
                      hex_string(kPollCall, kPollSiteBytes).c_str());
            pollNop_.note = "unexpected bytes in FalloutNV.exe (another patch?)";
            return;
        }
    }
    pollNop_.ready = true;
    log_.info("tweak: dinputPollNop sites ok: FalloutNV.exe 0x%08X / 0x%08X = %s", static_cast<unsigned>(kPollSiteKeyboard),
              static_cast<unsigned>(kPollSiteMouse), hex_string(pollNop_.sites[0].at, kPollSiteBytes).c_str());
}

void TweakControl::identifyTebTid() {
    tebTid_.name = "d3d9TebTid";
    tebTid_.needsJit = true;
    HMODULE m = GetModuleHandleA("d3d9.dll");
    const Image img = image_of(m);
    if (!img.base) {
        tebTid_.note = "d3d9.dll not loaded";
        return;
    }
    const std::string path = module_path(m);
    const auto base = static_cast<uint32_t>(reinterpret_cast<uintptr_t>(img.base));
    if (!GetProcAddress(m, "Direct3DCreate9") || !img.contains(kD3d9TidSlotRva, 4) ||
        !img.contains(kD3d9TidSiteRvas[kD3d9TidSites - 1], kD3d9TidSiteBytes)) {
        tebTid_.note = "d3d9.dll is not the expected DXVK build";
        log_.info("tweak: d3d9TebTid unavailable: %s (base %08X, size %08X) is not the expected DXVK build", path.c_str(),
                  static_cast<unsigned>(base), static_cast<unsigned>(img.size));
        return;
    }
    // The import slot must hold GetCurrentThreadId (kernel32's, or the kernelbase it forwards to).
    uint32_t slot = 0;
    std::memcpy(&slot, img.base + kD3d9TidSlotRva, 4);
    HMODULE k32 = GetModuleHandleA("kernel32.dll"), kb = GetModuleHandleA("kernelbase.dll");
    const auto want1 = static_cast<uint32_t>(reinterpret_cast<uintptr_t>(k32 ? GetProcAddress(k32, "GetCurrentThreadId") : nullptr));
    const auto want2 = static_cast<uint32_t>(reinterpret_cast<uintptr_t>(kb ? GetProcAddress(kb, "GetCurrentThreadId") : nullptr));
    if (slot == 0 || (slot != want1 && slot != want2)) {
        tebTid_.note = "d3d9.dll's import slot is not GetCurrentThreadId";
        log_.info("tweak: d3d9TebTid unavailable: %s base %08X: slot RVA %06X holds %08X, not GetCurrentThreadId",
                  path.c_str(), static_cast<unsigned>(base), static_cast<unsigned>(kD3d9TidSlotRva), static_cast<unsigned>(slot));
        return;
    }
    uint8_t call[kD3d9TidSiteBytes];
    call_indirect_bytes(base, kD3d9TidSlotRva, call);
    size_t matched = 0;
    for (uint32_t rva : kD3d9TidSiteRvas) {
        Site s;
        s.at = img.base + rva;
        s.n = kD3d9TidSiteBytes;
        std::memcpy(s.original, call, kD3d9TidSiteBytes);
        std::memcpy(s.patched, kTebTidLoad, kD3d9TidSiteBytes);
        if (site_state(s.at, s.original, s.patched, s.n) != PatchSite::Unknown) ++matched;
        tebTid_.sites.push_back(s);
    }
    if (matched != kD3d9TidSites) {
        tebTid_.note = "d3d9.dll's call sites do not match (another DXVK build?)";
        log_.info("tweak: d3d9TebTid unavailable: %s base %08X: %u/%u sites hold %s (another DXVK build?)", path.c_str(),
                  static_cast<unsigned>(base), static_cast<unsigned>(matched), static_cast<unsigned>(kD3d9TidSites),
                  hex_string(call, kD3d9TidSiteBytes).c_str());
        tebTid_.sites.clear();
        return;
    }
    tebTid_.ready = true;
    log_.info("tweak: d3d9TebTid sites ok: %s base %08X: 15/15 at RVA %06X..%06X = %s", path.c_str(),
              static_cast<unsigned>(base), static_cast<unsigned>(kD3d9TidSiteRvas[0]),
              static_cast<unsigned>(kD3d9TidSiteRvas[kD3d9TidSites - 1]), hex_string(call, kD3d9TidSiteBytes).c_str());
}

void TweakControl::identifyNoPump() {
    noPump_.name = "dinputNoPump";
    noPump_.needsJit = true;
    HMODULE m = GetModuleHandleA("dinput8.dll");
    const Image img = image_of(m);
    if (!img.base) {
        noPump_.note = "dinput8.dll not loaded";
        return;
    }
    const std::string path = module_path(m);
    const auto base = static_cast<uint32_t>(reinterpret_cast<uintptr_t>(img.base));
    if (!img.contains(0x40, sizeof kWineBuiltinMarker - 1) ||
        std::memcmp(img.base + 0x40, kWineBuiltinMarker, sizeof kWineBuiltinMarker - 1) != 0) {
        noPump_.note = "dinput8.dll is not Wine's builtin";
        log_.info("tweak: dinputNoPump unavailable: %s is not Wine's builtin dinput8", path.c_str());
        return;
    }
    uint8_t tail[kNoPumpTailBytes];
    no_pump_tail_bytes(base, tail);
    const uint8_t* fn = img.contains(kNoPumpFuncRva, 8) ? img.base + kNoPumpFuncRva : nullptr;
    const bool prologueOk = fn && (fn[0] == kNoPumpPrologue[0] || fn[0] == 0xC3) &&
                            std::memcmp(fn + 1, kNoPumpPrologue + 1, sizeof kNoPumpPrologue - 1) == 0;
    // The tail must occur exactly once in .text, at kNoPumpTailRva.
    size_t count = 0, hit = 0;
    uint32_t textRva = 0;
    for (unsigned i = 0; i < img.sectionCount; ++i) {
        const IMAGE_SECTION_HEADER& sh = img.sections[i];
        if (std::memcmp(sh.Name, ".text", 5) != 0 || !img.contains(sh.VirtualAddress, sh.Misc.VirtualSize)) continue;
        textRva = sh.VirtualAddress;
        count = find_all(img.base + sh.VirtualAddress, sh.Misc.VirtualSize, tail, kNoPumpTailBytes, &hit, 1);
    }
    uint32_t slot = 0;
    if (img.contains(kNoPumpSlotRva, 4)) std::memcpy(&slot, img.base + kNoPumpSlotRva, 4);
    HMODULE u32 = GetModuleHandleA("user32.dll");
    const auto want = static_cast<uint32_t>(reinterpret_cast<uintptr_t>(u32 ? GetProcAddress(u32, "MsgWaitForMultipleObjectsEx") : nullptr));
    if (!prologueOk || count != 1 || textRva + hit != kNoPumpTailRva || slot == 0 || slot != want) {
        noPump_.note = "dinput8.dll is not the expected Wine build";
        log_.info("tweak: dinputNoPump unavailable: %s base %08X: prologue %s (%s), tail matches %u (at RVA %06X), "
                  "slot %08X vs MsgWaitForMultipleObjectsEx %08X",
                  path.c_str(), static_cast<unsigned>(base), prologueOk ? "ok" : "wrong",
                  fn ? hex_string(fn, 8).c_str() : "-", static_cast<unsigned>(count),
                  static_cast<unsigned>(textRva + hit), static_cast<unsigned>(slot), static_cast<unsigned>(want));
        return;
    }
    Site s;
    s.at = img.base + kNoPumpFuncRva;
    s.n = 1;
    s.original[0] = kNoPumpPrologue[0];
    s.patched[0] = 0xC3;  // ret
    noPump_.sites.push_back(s);
    noPump_.ready = true;
    log_.info("tweak: dinputNoPump site ok: %s base %08X: check_dinput_events RVA %06X = %s, tail RVA %06X unique",
              path.c_str(), static_cast<unsigned>(base), static_cast<unsigned>(kNoPumpFuncRva), hex_string(fn, 8).c_str(),
              static_cast<unsigned>(kNoPumpTailRva));
}

const char* TweakControl::apply(CodePatch& p, bool on) {
    if (!p.ready) return "not available (see status)";
    if (p.needsJit && !arm64_) return "needs an ARM64 host";
    std::vector<PatchSite> states;
    for (const Site& s : p.sites) states.push_back(site_state(s.at, s.original, s.patched, s.n));
    switch (patch_plan(states.data(), states.size(), on)) {
        case PatchPlan::Nothing:
            return nullptr;
        case PatchPlan::Refuse:
            p.ready = false;
            p.note = "bytes changed since load (another patch?)";
            log_.info("tweak: %s: the bytes changed since load; leaving them alone", p.name);
            return "bytes changed since load";
        case PatchPlan::Write:
            break;
    }
    for (const Site& s : p.sites)
        if (!write_code(s.at, on ? s.patched : s.original, s.n)) {
            log_.info("tweak: %s: VirtualProtect failed (%lu)", p.name, GetLastError());
            return "VirtualProtect failed";
        }
    return p.on() == on ? nullptr : "write did not stick";
}

void TweakControl::changing(Tweak t, bool from, bool to, const char* source) {
    if (from == to) return;
    if (beforeChange_) beforeChange_("tweak");
    log_.info("tweak: %s %s -> %s (%s)", tweak_name(t), from ? "on" : "off", to ? "on" : "off", source);
}

const char* TweakControl::setCode(CodePatch& p, Tweak t, bool on) {
    const bool was = p.on();
    if (was == on) return nullptr;
    if (!p.ready) return "not available (see status)";
    if (p.needsJit && !arm64_) return "needs an ARM64 host";
    changing(t, was, on, "spike.setTweak");
    if (const char* e = apply(p, on)) {
        log_.info("tweak: %s failed: %s", tweak_name(t), e);
        return e;
    }
    return nullptr;
}

void TweakControl::init(const Init& in) {
    arm64_ = host_is_arm64();
    identifyPollNop();
    identifyTebTid();
    identifyNoPump();
    if (in.nopDinputPoll == AutoMode::On || (in.nopDinputPoll == AutoMode::Auto && in.underWine)) {
        const char* e = pollNop_.ready ? apply(pollNop_, true) : "not available";
        log_.info("tweak: dinputPollNop %s ([Input] NopDinputPoll=%s)", e ? e : "on", auto_mode_name(in.nopDinputPoll));
    }
    if (in.d3d9TebThreadId) {
        const char* e = apply(tebTid_, true);
        log_.info("tweak: d3d9TebTid %s ([D3D] TebThreadId=on)", e ? e : "on");
    }
    if (in.noDinputPump) {
        noPumpPending_ = true;
        log_.info("tweak: dinputNoPump armed for the first PostLoadGame ([Input] NoDinputPump=on)");
    }
}

void TweakControl::onPostLoadGame() {
    if (postLoadSeen_) return;
    postLoadSeen_ = true;
    if (!noPumpPending_) return;
    noPumpPending_ = false;
    const char* e = apply(noPump_, true);
    log_.info("tweak: dinputNoPump %s (first PostLoadGame)", e ? e : "on");
}

const char* TweakControl::set(Tweak t, bool on) {
    switch (t) {
        case Tweak::FastQpc: {
            const bool was = clock_.qpcState().on;
            if (was == on) return nullptr;
            if (!clock_.qpcState().available) return "fastQpc: not available (see status)";
            changing(t, was, on, "spike.setTweak");
            return clock_.setQpc(on);
        }
        case Tweak::FastTgt: {
            const bool was = clock_.tgtState().on;
            if (was == on) return nullptr;
            if (!clock_.tgtState().available) return "fastTgt: not available (see status)";
            changing(t, was, on, "spike.setTweak");
            return clock_.setTgt(on);
        }
        case Tweak::DinputPollNop:
            return setCode(pollNop_, t, on);
        case Tweak::D3d9TebTid:
            return setCode(tebTid_, t, on);
        case Tweak::DinputNoPump:
            if (!postLoadSeen_) {  // the startup movies poll input before the message loop runs
                if (noPumpPending_ != on) log_.info("tweak: dinputNoPump %s for the first PostLoadGame", on ? "armed" : "disarmed");
                noPumpPending_ = on;
                return nullptr;
            }
            return setCode(noPump_, t, on);
    }
    return "bad tweak";
}

TweakStatus TweakControl::status() const {
    TweakStatus s;
    s[Tweak::FastQpc] = clock_.qpcState();
    s[Tweak::FastTgt] = clock_.tgtState();
    auto code = [&](const CodePatch& p, TweakState& st) {
        st.on = p.on();
        st.available = p.ready && (!p.needsJit || arm64_);
        if (!p.ready) st.note = p.note;
        else if (p.needsJit && !arm64_) st.note = "needs an ARM64 host";
    };
    code(pollNop_, s[Tweak::DinputPollNop]);
    code(tebTid_, s[Tweak::D3d9TebTid]);
    code(noPump_, s[Tweak::DinputNoPump]);
    if (!postLoadSeen_ && s[Tweak::DinputNoPump].available)
        s[Tweak::DinputNoPump].note = noPumpPending_ ? "armed: on at the first PostLoadGame" : "applies after the first PostLoadGame";
    return s;
}

}  // namespace ttwds::game
