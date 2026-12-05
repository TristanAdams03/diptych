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
            {"munny", nullptr},
            {"tornPages", nullptr},
            {"sora", nullptr},
            {"allies", nullptr},
            {"forms", nullptr},
            {"magic", nullptr},
            {"summons", nullptr},
            {"reportsMask", nullptr},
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

    const auto munny = safe_u32(mem, off->save + 0x2440);
    const auto tornPages = safe_u8(mem, off->save + 0x3598);

    nlohmann::json sora = read_slot_hp_mp(mem, off->slot1);
    sora["driveCharge"] = opt_json(safe_u8(mem, off->slot1 + 0x1B0));
    sora["drive"] = opt_json(safe_u8(mem, off->slot1 + 0x1B1));
    sora["maxDrive"] = opt_json(safe_u8(mem, off->slot1 + 0x1B2));
    sora["level"] = opt_json(safe_u8(mem, off->save + 0x24FF));
    const auto soraWep = safe_bytes(mem, off->save + 0x24F0, 2);
    sora["weaponId"] = soraWep
        ? nlohmann::json(static_cast<uint16_t>(static_cast<uint16_t>((*soraWep)[0]) |
                                               (static_cast<uint16_t>((*soraWep)[1]) << 8)))
        : nlohmann::json(nullptr);

    std::optional<std::vector<uint8_t>> worldParty;
    if (now && (*now)[0] < 19) {
        worldParty = safe_bytes(mem, off->save + 0x3534 + static_cast<uintptr_t>((*now)[0]) * 4, 4);
    }
    nlohmann::json allies = nlohmann::json::array();
    nlohmann::json ally0 = read_slot_hp_mp(mem, off->slot1 - kKh2NextSlot);
    ally0["charId"] = worldParty ? nlohmann::json((*worldParty)[1]) : nlohmann::json(nullptr);
    nlohmann::json ally1 = read_slot_hp_mp(mem, off->slot1 - 2 * kKh2NextSlot);
    ally1["charId"] = worldParty ? nlohmann::json((*worldParty)[2]) : nlohmann::json(nullptr);
    allies.push_back(std::move(ally0));
    allies.push_back(std::move(ally1));

    const auto itemSet1 = safe_u8(mem, off->save + 0x36C0);
    const auto itemSet5 = safe_u8(mem, off->save + 0x36C4);
    const auto itemSet6 = safe_u8(mem, off->save + 0x36C5);
    const auto itemSet7 = safe_u8(mem, off->save + 0x36C6);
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

    const nlohmann::json magic = {
        {"fire", opt_json(safe_u8(mem, off->save + 0x3594))},
        {"blizzard", opt_json(safe_u8(mem, off->save + 0x3595))},
        {"thunder", opt_json(safe_u8(mem, off->save + 0x3596))},
        {"cure", opt_json(safe_u8(mem, off->save + 0x3597))},
        {"magnet", opt_json(safe_u8(mem, off->save + 0x35CF))},
        {"reflect", opt_json(safe_u8(mem, off->save + 0x35D0))},
    };

    const nlohmann::json summons = {
        {"stitch", itemSet1 ? nlohmann::json((*itemSet1 & 0x01) != 0) : nlohmann::json(nullptr)},
        {"chickenLittle", itemSet1 ? nlohmann::json((*itemSet1 & 0x08) != 0) : nlohmann::json(nullptr)},
        {"genie", itemSet5 ? nlohmann::json((*itemSet5 & 0x10) != 0) : nlohmann::json(nullptr)},
        {"peterPan", itemSet5 ? nlohmann::json((*itemSet5 & 0x20) != 0) : nlohmann::json(nullptr)},
    };

    nlohmann::json reportsMask = nullptr;
    if (itemSet5 && itemSet6 && itemSet7) {
        const uint16_t mask = static_cast<uint16_t>(
            ((*itemSet5 >> 6) & 0x03) |
            (static_cast<uint16_t>(*itemSet6) << 2) |
            ((static_cast<uint16_t>(*itemSet7) & 0x07) << 10));
        reportsMask = mask;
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
        {"munny", opt_json(munny)},
        {"tornPages", opt_json(tornPages)},
        {"sora", std::move(sora)},
        {"allies", std::move(allies)},
        {"forms", std::move(forms)},
        {"magic", magic},
        {"summons", summons},
        {"reportsMask", std::move(reportsMask)},
        {"proofs", std::move(proofs)},
    };
}

}  // namespace diptych::core
