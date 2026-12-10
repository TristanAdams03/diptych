#include "game/tweaks.h"

#include <cctype>
#include <cstring>

namespace ttwds::game {

const char* tweak_name(Tweak t) {
    switch (t) {
        case Tweak::FastQpc: return "fastQpc";
        case Tweak::FastTgt: return "fastTgt";
        case Tweak::DinputPollNop: return "dinputPollNop";
        case Tweak::D3d9TebTid: return "d3d9TebTid";
        case Tweak::DinputNoPump: return "dinputNoPump";
    }
    return "?";
}

bool parse_tweak(std::string_view s, Tweak& out) {
    auto same = [](std::string_view a, const char* b) {
        if (a.size() != std::strlen(b)) return false;
        for (size_t i = 0; i < a.size(); ++i)
            if (std::tolower(static_cast<unsigned char>(a[i])) != std::tolower(static_cast<unsigned char>(b[i]))) return false;
        return true;
    };
    for (Tweak t : kTweaks) {
        if (same(s, tweak_name(t))) {
            out = t;
            return true;
        }
    }
    return false;
}

nlohmann::json tweak_status_json(const TweakStatus& s) {
    nlohmann::json j = nlohmann::json::object();
    for (Tweak t : kTweaks) {
        const TweakState& st = s[t];
        nlohmann::json e{{"on", st.on}, {"available", st.available}};
        if (!st.note.empty()) e["note"] = st.note;
        j[tweak_name(t)] = std::move(e);
    }
    return j;
}

proto::CommandResult tweak_command(ITweakControl* c, const proto::TweakArgs& args) {
    proto::CommandResult r;
    if (!c) {
        r.error = "tweaks unavailable";
        return r;
    }
    if (args.name) {
        Tweak t = Tweak::FastQpc;
        if (!parse_tweak(*args.name, t)) {
            r.error = "bad tweak";
            return r;
        }
        if (const char* e = c->set(t, args.on.value_or(false))) {
            r.error = e;
            return r;
        }
    }
    r.ok = true;
    r.data = tweak_status_json(c->status());
    return r;
}

PatchSite classify_site(const uint8_t* cur, const uint8_t* original, const uint8_t* patched, size_t n) {
    if (!cur) return PatchSite::Unknown;
    if (std::memcmp(cur, original, n) == 0) return PatchSite::Original;
    if (std::memcmp(cur, patched, n) == 0) return PatchSite::Patched;
    return PatchSite::Unknown;
}

PatchPlan patch_plan(const PatchSite* sites, size_t n, bool wantOn) {
    if (!sites || n == 0) return PatchPlan::Refuse;
    const PatchSite from = wantOn ? PatchSite::Original : PatchSite::Patched;
    const PatchSite to = wantOn ? PatchSite::Patched : PatchSite::Original;
    bool allFrom = true, allTo = true;
    for (size_t i = 0; i < n; ++i) {
        allFrom = allFrom && sites[i] == from;
        allTo = allTo && sites[i] == to;
    }
    if (allTo) return PatchPlan::Nothing;
    if (allFrom) return PatchPlan::Write;
    return PatchPlan::Refuse;
}

size_t find_all(const uint8_t* hay, size_t n, const uint8_t* needle, size_t m, size_t* hits, size_t maxHits) {
    if (!hay || !needle || m == 0 || n < m) return 0;
    size_t count = 0;
    for (size_t i = 0; i + m <= n; ++i) {
        if (hay[i] != needle[0] || std::memcmp(hay + i, needle, m) != 0) continue;
        if (hits && count < maxHits) hits[count] = i;
        ++count;
    }
    return count;
}

std::string hex_string(const uint8_t* b, size_t n) {
    static const char digits[] = "0123456789abcdef";
    std::string out;
    out.reserve(n * 3);
    for (size_t i = 0; i < n; ++i) {
        if (i) out += ' ';
        out += digits[b[i] >> 4];
        out += digits[b[i] & 15];
    }
    return out;
}

namespace {
void put_le32(uint8_t* out, uint32_t v) {
    for (int i = 0; i < 4; ++i) out[i] = static_cast<uint8_t>(v >> (8 * i));
}
}  // namespace

void call_indirect_bytes(uint32_t moduleBase, uint32_t slotRva, uint8_t out[6]) {
    out[0] = 0xFF;
    out[1] = 0x15;
    put_le32(out + 2, moduleBase + slotRva);
}

void no_pump_tail_bytes(uint32_t moduleBase, uint8_t out[kNoPumpTailBytes]) {
    const uint8_t head[8] = {0xC7, 0x44, 0x24, 0x10, 0x00, 0x00, 0x00, 0x00};
    std::memcpy(out, head, sizeof head);
    call_indirect_bytes(moduleBase, kNoPumpSlotRva, out + 8);
    out[14] = 0x5D;
    out[15] = 0xC3;
}

}  // namespace ttwds::game
