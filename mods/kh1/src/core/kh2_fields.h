#pragma once
// Kingdom Hearts II Final Mix (PC 1.0.0.10) state reader.
// Offsets come from KH2-Lua-Library / SteamShared-1_0_0_10.lua, GoA ROM.lua, and kh2memaddresses.json.
#include <cstdint>
#include <optional>

#include <nlohmann/json.hpp>

#include "core/kh1_fields.h"
#include "core/version_gate.h"

namespace diptych::core {

inline constexpr uint16_t kKh2Port = 7971;
inline constexpr uintptr_t kKh2NextSlot = 0x278;

struct Kh2Offsets {
    uintptr_t now;
    uintptr_t save;
    uintptr_t slot1;
    uintptr_t cutNow;
    uintptr_t btlTyp;
    uintptr_t pause;
    uintptr_t currentOpenMenu;
    uintptr_t loadingIndicator;  // 0 when unavailable (EGS 1.0.0.10)
};

// Returns the offset table for a known KH2 build, or std::nullopt for Unknown.
std::optional<Kh2Offsets> kh2_offsets(Kh2Build build);

// Reads all live KH2 fields (location, party, forms, proofs, flags) into state frame data JSON.
// When `supported` is false (or build is Unknown), emits null fields without touching `mem`.
// Individual faulting reads null only the affected field.
nlohmann::json kh2_spike_state(IMemory& mem, Kh2Build build, uint64_t seq, int64_t ms, bool supported);

}  // namespace diptych::core
