#include "core/kh1_fields.h"

#include <cstdio>

namespace diptych::core {

using nlohmann::json;

namespace {
constexpr Kh1Offsets kSteamOffsets{
    kWorldOffset, kRoomOffset, kWorldAltOffset, kSoraHpOffset, kSoraHpMaxOffset,
    kMenuOffset, kCutsceneOffset, kGummiOffset, kInputOffset, false,
};

// EGS 1.0.0.10 offsets (source: KH1-LUA-LIBRARY EGSGlobal_1_0_0_10.lua + 1fmAPConnector.lua).
constexpr Kh1Offsets kEgsOffsets{
    0x2340ECC,  // world
    0x2340EC4,  // room
    0x2340E5C,  // worldAlt (_WorldNumber)
    0x2D5D64C,  // soraHp
    0x2D5D650,  // soraHpMax
    0x232E980,  // menu
    0x237CEE0,  // cutscene
    0x50832D,   // inGummi (u8 flag on EGS)
    0x23413B4,  // inputAddress
    true,
};

// Runs one read; a failed or throwing read yields null.
template <class F>
json field(F&& f) {
    try {
        return f();
    } catch (...) {
        return nullptr;
    }
}

json u8_field(IMemory& m, uintptr_t off) {
    return field([&]() -> json {
        auto v = m.u8(off);
        if (!v) return nullptr;
        return *v;
    });
}

// A 4-byte read reported as "any byte non-zero".
json flag32_field(IMemory& m, uintptr_t off) {
    return field([&]() -> json {
        auto v = m.u32(off);
        if (!v) return nullptr;
        return *v != 0;
    });
}

std::string hex32(uint32_t v) {
    char buf[16];
    std::snprintf(buf, sizeof buf, "0x%08x", static_cast<unsigned>(v));
    return buf;
}
}  // namespace

std::string to_hex(const std::vector<uint8_t>& b) {
    static const char* digits = "0123456789abcdef";
    std::string s;
    s.reserve(b.size() * 2);
    for (uint8_t x : b) {
        s.push_back(digits[x >> 4]);
        s.push_back(digits[x & 0xF]);
    }
    return s;
}

std::optional<Kh1Offsets> kh1_offsets(Build build) {
    switch (build) {
        case Build::Steam1002: return kSteamOffsets;
        case Build::Egs10010: return kEgsOffsets;
        default: return std::nullopt;
    }
}

json kh1_spike_state(IMemory& m, int64_t seq, int64_t ms, bool supported) {
    return kh1_spike_state(m, Build::Steam1002, seq, ms, supported);
}

json kh1_spike_state(IMemory& m, Build build, int64_t seq, int64_t ms, bool supported) {
    json d = json::object();
    d["seq"] = seq;
    d["ms"] = ms;
    const std::optional<Kh1Offsets> off = supported ? kh1_offsets(build) : std::nullopt;
    if (!off) {
        for (const char* k : {"world", "room", "worldAlt", "soraHp", "soraHpMax", "inMenu", "inCutscene",
                              "inGummi", "inputBytes"})
            d[k] = nullptr;
        return d;
    }
    d["world"] = u8_field(m, off->world);
    d["room"] = u8_field(m, off->room);
    d["worldAlt"] = u8_field(m, off->worldAlt);
    d["soraHp"] = u8_field(m, off->soraHp);
    d["soraHpMax"] = u8_field(m, off->soraHpMax);
    d["inMenu"] = field([&]() -> json {
        auto v = m.u8(off->menu);
        if (!v) return nullptr;
        return *v != 0;
    });
    d["inCutscene"] = flag32_field(m, off->cutscene);
    d["inGummi"] = off->gummiIsU8 ? field([&]() -> json {
        auto v = m.u8(off->gummi);
        if (!v) return nullptr;
        return *v != 0;
    }) : flag32_field(m, off->gummi);
    d["inputBytes"] = field([&]() -> json {
        auto b = m.bytes(off->input, 4);
        if (!b || b->size() != 4) return nullptr;
        return to_hex(*b);
    });
    return d;
}

std::string spike_state_frame(const json& data) {
    return json{{"type", "state"}, {"topic", "kh1.spike"}, {"data", data}}.dump();
}

bool safe_now(IMemory& m, Build build) {
    try {
        const auto off = kh1_offsets(build);
        if (!off) return false;
        auto menu = m.u8(off->menu);
        if (!menu || *menu != 0) return false;
        auto cut = m.u32(off->cutscene);
        if (!cut || *cut != 0) return false;
        if (off->gummiIsU8) {
            auto gummi = m.u8(off->gummi);
            if (!gummi || *gummi != 0) return false;
        } else {
            auto gummi = m.u32(off->gummi);
            if (!gummi || *gummi != 0) return false;
        }
        return true;
    } catch (...) {
        return false;
    }
}

// ---- DisablingMemory --------------------------------------------------------------------------

void DisablingMemory::fault_(const Key& k) {
    if (!disabled_.insert(k).second) return;
    if (onFault_) {
        try {
            onFault_(k.off);
        } catch (...) {
        }
    }
}

std::optional<uint8_t> DisablingMemory::u8(uintptr_t off) {
    const Key k{off, 1};
    if (off_(k)) return std::nullopt;
    std::optional<uint8_t> v;
    try {
        v = inner_.u8(off);
    } catch (...) {
    }
    if (!v) fault_(k);
    return v;
}

std::optional<uint32_t> DisablingMemory::u32(uintptr_t off) {
    const Key k{off, 4};
    if (off_(k)) return std::nullopt;
    std::optional<uint32_t> v;
    try {
        v = inner_.u32(off);
    } catch (...) {
    }
    if (!v) fault_(k);
    return v;
}

std::optional<std::vector<uint8_t>> DisablingMemory::bytes(uintptr_t off, size_t n) {
    // Distinct from u8/u32 at the same offset: width n + 8 never collides with 1 or 4.
    const Key k{off, n + 8};
    if (off_(k)) return std::nullopt;
    std::optional<std::vector<uint8_t>> v;
    try {
        v = inner_.bytes(off, n);
    } catch (...) {
    }
    if (!v) fault_(k);
    return v;
}

// ---- RawWatch ---------------------------------------------------------------------------------

std::vector<std::string> RawWatch::poll(IMemory& m, Build build) {
    std::vector<std::string> out;
    const auto off = kh1_offsets(build);
    if (!off) return out;
    std::optional<uint32_t> cut;
    std::optional<std::vector<uint8_t>> hp;
    try {
        cut = m.u32(off->cutscene);
    } catch (...) {
    }
    try {
        hp = m.bytes(off->soraHpMax - 1, 5);
    } catch (...) {
    }
    if (!cutscene_ || *cutscene_ != cut) {
        cutscene_ = cut;
        if (cutsceneLines_ < kMaxLinesPerField)
            out.push_back("debug: inCutscene raw u32 " + (cut ? hex32(*cut) : std::string("unreadable")));
        else if (cutsceneLines_ == kMaxLinesPerField)
            out.push_back("debug: inCutscene raw changes suppressed from here on");
        ++cutsceneLines_;
    }
    if (!maxHp_ || *maxHp_ != hp) {
        maxHp_ = hp;
        if (maxHpLines_ < kMaxLinesPerField)
            out.push_back("debug: maxHP raw bytes [maxHP-1..maxHP+3] " + (hp ? to_hex(*hp) : std::string("unreadable")));
        else if (maxHpLines_ == kMaxLinesPerField)
            out.push_back("debug: maxHP raw changes suppressed from here on");
        ++maxHpLines_;
    }
    return out;
}

}  // namespace diptych::core
