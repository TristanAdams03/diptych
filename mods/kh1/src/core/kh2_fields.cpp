#include "core/kh2_fields.h"

#include <array>
#include <optional>
#include <vector>

namespace diptych::core {

namespace {
constexpr Kh2Offsets kSteam10010{
    0x0717008,  // Now
    0x09A98B0,  // Save
    0x2A23598,  // Slot1
    0x0B64F98,  // CutNow
    0x2A11404,  // BtlTyp
    0x0ABB878,  // Pause
    0x07435D0,  // CurrentOpenMenu
    0x08EC5B0,  // LoadingIndicator
};

constexpr Kh2Offsets kEgs10010{
    0x0716DF8,  // Now
    0x09A9330,  // Save
    0x2A23018,  // Slot1
    0x0B64A18,  // CutNow
    0x2A10E84,  // BtlTyp
    0x0ABB2F8,  // Pause
    0x0743350,  // CurrentOpenMenu
    0,          // LoadingIndicator
};

std::optional<uint8_t> safe_u8(IMemory& mem, uintptr_t off) {
    try {
        return mem.u8(off);
    } catch (...) {
        return std::nullopt;
    }
}

std::optional<uint32_t> safe_u32(IMemory& mem, uintptr_t off) {
    try {
        return mem.u32(off);
    } catch (...) {
        return std::nullopt;
    }
}

std::optional<std::vector<uint8_t>> safe_bytes(IMemory& mem, uintptr_t off, size_t len) {
    try {
        auto b = mem.bytes(off, len);
        if (b && b->size() == len) return b;
    } catch (...) {
    }
    return std::nullopt;
}

template <typename T>
nlohmann::json opt_json(const std::optional<T>& v) {
    if (!v) return nullptr;
    return nlohmann::json(*v);
}

nlohmann::json read_slot_hp_mp(IMemory& mem, uintptr_t slot) {
    return {
        {"hp", opt_json(safe_u32(mem, slot + 0x000))},
        {"maxHp", opt_json(safe_u32(mem, slot + 0x004))},
        {"mp", opt_json(safe_u32(mem, slot + 0x180))},
        {"maxMp", opt_json(safe_u32(mem, slot + 0x184))},
    };
}

struct FormSpec {
    const char* name;
    uintptr_t levelOff;
    uintptr_t maskOff;
    uint8_t maskBit;
};

constexpr std::array<FormSpec, 5> kFormSpecs{{
    {"valor", 0x32F6, 0x36C0, 0x02},
    {"wisdom", 0x332E, 0x36C0, 0x04},
    {"limit", 0x3366, 0x36CA, 0x08},
    {"master", 0x339E, 0x36C0, 0x40},
    {"final", 0x33D6, 0x36C0, 0x10},
}};
}  // namespace

std::optional<Kh2Offsets> kh2_offsets(Kh2Build build) {
    switch (build) {
        case Kh2Build::Steam10010:
            return kSteam10010;
        case Kh2Build::Egs10010:
            return kEgs10010;
        default:
            return std::nullopt;
    }
}

nlohmann::json kh2_spike_state(IMemory& mem, Kh2Build build, uint64_t seq, int64_t ms, bool supported) {
    const std::optional<Kh2Offsets> off = supported ? kh2_offsets(build) : std::nullopt;
    if (!off) {
        return {
            {"seq", seq},
            {"ms", ms},
            {"worldId", nullptr},
            {"roomId", nullptr},
            {"doorId", nullptr},
            {"saveReady", nullptr},
            {"inCutscene", nullptr},
            {"battleType", nullptr},
            {"pauseMenu", nullptr},
            {"openMenu", nullptr},
            {"loading", nullptr},
            {"sora", nullptr},
            {"allies", nullptr},
            {"forms", nullptr},
            {"proofs", nullptr},
        };
    }

    const auto now = safe_bytes(mem, off->now, 4);
    nlohmann::json worldId = nullptr;
    nlohmann::json roomId = nullptr;
    nlohmann::json doorId = nullptr;
    if (now) {
        worldId = (*now)[0];
        roomId = (*now)[1];
        doorId = static_cast<uint16_t>(static_cast<uint16_t>((*now)[2]) |
                                       (static_cast<uint16_t>((*now)[3]) << 8));
    }

    const auto saveHdr = safe_bytes(mem, off->save, 4);
    nlohmann::json saveReady = nullptr;
    if (saveHdr) {
        saveReady = ((*saveHdr)[0] == 'K' && (*saveHdr)[1] == 'H' && (*saveHdr)[2] == '2' && (*saveHdr)[3] == 'J');
    }

    const auto cutNow = safe_u8(mem, off->cutNow);
    const auto battleType = safe_u8(mem, off->btlTyp);
    const auto pauseMenu = safe_u8(mem, off->pause);
    const auto openMenu = safe_u8(mem, off->currentOpenMenu);
    nlohmann::json loading = false;
    if (off->loadingIndicator != 0) {
        const auto ld = safe_u8(mem, off->loadingIndicator);
        loading = ld ? nlohmann::json(*ld != 0) : nlohmann::json(nullptr);
    }

    nlohmann::json sora = read_slot_hp_mp(mem, off->slot1);
    sora["driveCharge"] = opt_json(safe_u8(mem, off->slot1 + 0x1B0));
    sora["drive"] = opt_json(safe_u8(mem, off->slot1 + 0x1B1));
    sora["maxDrive"] = opt_json(safe_u8(mem, off->slot1 + 0x1B2));
    sora["level"] = opt_json(safe_u8(mem, off->save + 0x24FF));

    nlohmann::json allies = nlohmann::json::array();
    allies.push_back(read_slot_hp_mp(mem, off->slot1 - kKh2NextSlot));
    allies.push_back(read_slot_hp_mp(mem, off->slot1 - 2 * kKh2NextSlot));

    const auto itemSet1 = safe_u8(mem, off->save + 0x36C0);
    const auto itemSet11 = safe_u8(mem, off->save + 0x36CA);
    nlohmann::json forms = nlohmann::json::object();
    for (const FormSpec& f : kFormSpecs) {
        const auto& bits = (f.maskOff == 0x36CA) ? itemSet11 : itemSet1;
        nlohmann::json unlocked = bits ? nlohmann::json((*bits & f.maskBit) != 0) : nlohmann::json(nullptr);
        forms[f.name] = {
            {"unlocked", std::move(unlocked)},
            {"level", opt_json(safe_u8(mem, off->save + f.levelOff))},
        };
    }

    const nlohmann::json proofs = {
        {"connection", opt_json(safe_u8(mem, off->save + 0x36B2))},
        {"nonexistence", opt_json(safe_u8(mem, off->save + 0x36B3))},
        {"peace", opt_json(safe_u8(mem, off->save + 0x36B4))},
    };

    return {
        {"seq", seq},
        {"ms", ms},
        {"worldId", std::move(worldId)},
        {"roomId", std::move(roomId)},
        {"doorId", std::move(doorId)},
        {"saveReady", std::move(saveReady)},
        {"inCutscene", cutNow ? nlohmann::json(*cutNow != 0) : nlohmann::json(nullptr)},
        {"battleType", opt_json(battleType)},
        {"pauseMenu", opt_json(pauseMenu)},
        {"openMenu", opt_json(openMenu)},
        {"loading", std::move(loading)},
        {"sora", std::move(sora)},
        {"allies", std::move(allies)},
        {"forms", std::move(forms)},
        {"proofs", std::move(proofs)},
    };
}

}  // namespace diptych::core
