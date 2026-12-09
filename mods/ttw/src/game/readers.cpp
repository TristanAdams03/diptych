// Spike readers for FNV 1.4.0.525. Source citations use the commits pinned in
// docs/superpowers/specs/research/nvse-plugin.md:
//   X  = xNVSE/NVSE tag 6.4.9, nvse/nvse/...
//   J  = jazzisparis/JIP-LN-NVSE 5a30ac43 (GPL-3.0) - offsets/addresses only, no code copied
//   JG = carxt/JohnnyGuitarNVSE c87905e6 (LGPL-2.1) - addresses only, no code copied
#include "game/readers.h"

#include <cmath>
#include <cstdio>
#include <cstring>

#include "game/engine.h"
#include "game/format.h"
#include "game/log.h"
#include "game/perf.h"
#include "game/seh.h"

#include "nvse/GameAPI.h"
#include "nvse/GameData.h"
#include "nvse/GameExtraData.h"
#include "nvse/GameForms.h"
#include "nvse/GameObjects.h"
#include "nvse/GameRTTI.h"
#include "nvse/GameUI.h"
#include "nvse/PluginAPI.h"

namespace ttwds::game {

namespace {

constexpr const char* kDcGlobal = "bInDCWasteland";
constexpr const char* kNvGlobal = "bInNVWasteland";
constexpr const char* kHourGlobal = "GameHour";
constexpr const char* kDayGlobal = "GameDay";
constexpr const char* kMonthGlobal = "GameMonth";
constexpr const char* kYearGlobal = "GameYear";
constexpr uint32_t kMaxListNodes = 1u << 16;  // bound every engine list walk

// X GameObjects.cpp:52 - g_thePlayer = (PlayerCharacter**)0x011DEA3C.
PlayerCharacter* player() { return g_thePlayer ? *g_thePlayer : nullptr; }

bool is_type(const TESForm* f, UInt8 type) { return f && f->typeID == type; }

// ---- batched actor values + active quest ----------------------------------------------------
struct VitalsBundleRead {
    bool ok = false;
    float hp = 0, hpMax = 0, ap = 0, apMax = 0, weight = 0, carryMax = 0, rads = 0;
    UInt16 level = 0;
    UInt8 hardcoreFlag = 0;
    UInt32 hardcoreRaw = 0;
    float h2o = 0, fod = 0, slp = 0;
    float limbs[6] = {};
    float dt = 0, dr = 0, karma = 0, xp = 0;
    char activeQuest[96] = {};
};

void read_vitals_bundle(void* ctx) {
    auto* r = static_cast<VitalsBundleRead*>(ctx);
    PlayerCharacter* p = player();
    if (!p) return;
    r->hp = p->avOwner.Fn_03(eActorVal_Health);
    r->hpMax = p->avOwner.Fn_08(eActorVal_Health);
    r->ap = p->avOwner.Fn_03(eActorVal_ActionPoints);
    r->apMax = p->avOwner.Fn_08(eActorVal_ActionPoints);
    r->weight = p->avOwner.Fn_03(eActorVal_InventoryWeight);
    r->carryMax = p->avOwner.Fn_03(eActorVal_CarryWeight);
    r->rads = p->avOwner.Fn_03(eActorVal_RadLevel);
    r->level = p->avOwner.Fn_0A();
    r->hardcoreFlag = static_cast<UInt8>(p->isHardcore);
    r->hardcoreRaw = *reinterpret_cast<const UInt32*>(reinterpret_cast<const char*>(p) + 0x7BC);
    if (r->hardcoreFlag != 0) {
        r->h2o = p->avOwner.Fn_03(eActorVal_Dehydration);
        r->fod = p->avOwner.Fn_03(eActorVal_Hunger);
        r->slp = p->avOwner.Fn_03(eActorVal_Sleepdeprevation);
    }
    for (UInt32 i = 0; i < 6; ++i) r->limbs[i] = p->avOwner.Fn_03(eActorVal_Head + i);
    r->dt = p->avOwner.Fn_03(eActorVal_Damagethreshold);
    r->dr = p->avOwner.Fn_03(eActorVal_DamageResistance);
    r->karma = p->avOwner.Fn_03(eActorVal_Karma);
    r->xp = p->avOwner.Fn_03(eActorVal_XP);
    if (is_type(p->quest, kFormType_TESQuest) && p->quest->fullName.name.m_data) {
        seh_copy_cstr(p->quest->fullName.name.m_data, r->activeQuest, sizeof r->activeQuest);
    }
    r->ok = true;
}

// ---- TTW globals ----------------------------------------------------------------------------
struct GlobalScan {
    UInt32 dc = 0, nv = 0, hour = 0, day = 0, month = 0, year = 0, seen = 0;
};
// X GameData.h:239 DataHandler::globalList (tList<TESGlobal> @0xE8; J GameData.h:203);
// X GameForms.h:1782 TESGlobal::name keeps the EDID at runtime (String @0x18).
void scan_globals(void* ctx) {
    auto* r = static_cast<GlobalScan*>(ctx);
    DataHandler* dh = DataHandler::Get();
    if (!dh) return;
    uint32_t n = 0;
    for (auto it = dh->globalList.Begin(); !it.End() && n < kMaxListNodes; ++it, ++n) {
        TESGlobal* g = it.Get();
        if (!is_type(g, kFormType_TESGlobal) || !g->name.m_data) continue;
        ++r->seen;
        if (!r->dc && _stricmp(g->name.m_data, kDcGlobal) == 0) r->dc = g->refID;
        if (!r->nv && _stricmp(g->name.m_data, kNvGlobal) == 0) r->nv = g->refID;
        if (!r->hour && _stricmp(g->name.m_data, kHourGlobal) == 0) r->hour = g->refID;
        if (!r->day && _stricmp(g->name.m_data, kDayGlobal) == 0) r->day = g->refID;
        if (!r->month && _stricmp(g->name.m_data, kMonthGlobal) == 0) r->month = g->refID;
        if (!r->year && _stricmp(g->name.m_data, kYearGlobal) == 0) r->year = g->refID;
    }
}

struct GlobalBatch {
    struct Slot {
        UInt32 id = 0;
        const char* expect = nullptr;
        bool ok = false;
        float value = 0;
    } slots[6] = {};
};
// Re-resolve by FormID every read (X GameAPI.cpp:198 LookupFormByID 0x4F9620), confirm it is
// still the same GLOB by type and EDID, then read TESGlobal::data (X GameForms.h:1785, @0x24).
void read_globals_batch(void* ctx) {
    auto* b = static_cast<GlobalBatch*>(ctx);
    for (auto& s : b->slots) {
        if (!s.id || !s.expect) continue;
        TESForm* f = LookupFormByID(s.id);
        if (!is_type(f, kFormType_TESGlobal)) continue;
        auto* g = static_cast<TESGlobal*>(f);
        if (!g->name.m_data || _stricmp(g->name.m_data, s.expect) != 0) continue;
        s.value = g->data;
        s.ok = true;
    }
}

// ---- system colors --------------------------------------------------------------------------
struct ColorRead {
    bool mgr = false, ok = false;
    UInt32 raw[5] = {};
};
// Singleton pointer: J GameUI.h:2128 `*(SystemColorManager**)0x11D8A88` (a plain read; JG's
// ThisCall(0x718B60) getter is not used so nothing gets constructed).
// Per-type color: JG internal/decoding.h:248 GetColor = thiscall 0x7190A0(mgr, type), used by
// JG GetSystemColor (functions/fn_ui.cpp:189-197) as `>> 8` -> 0xRRGGBB. J GameUI.cpp:224-237
// (SetColorRGB) stores 0xRRGGBBFF, so a plausible raw value has alpha 0xFF.
// Types 1..5 = HUD main, HUD alt, terminal, Pip-Boy, main menu (GECK wiki GetSystemColor).
void read_colors(void* ctx) {
    auto* r = static_cast<ColorRead*>(ctx);
    void* mgr = *reinterpret_cast<void**>(0x11D8A88);
    if (!mgr) return;
    r->mgr = true;
    for (UInt32 type = 1; type <= 5; ++type) r->raw[type - 1] = ThisStdCall<UInt32>(0x7190A0, mgr, type);
    r->ok = true;
}

// ---- TTW loaded -----------------------------------------------------------------------------
struct ModIndexRead {
    UInt32 index = 0xFF;
};
// X GameData.cpp:55-58 DataHandler::GetModIndex -> 0xFF when the file is not loaded.
void read_ttw_index(void* ctx) {
    auto* r = static_cast<ModIndexRead*>(ctx);
    DataHandler* dh = DataHandler::Get();
    if (!dh) return;
    r->index = dh->GetModIndex("TaleOfTwoWastelands.esm");
}

// ---- menu / loading state ------------------------------------------------------------------
struct MenuRead {
    bool loading = false, menuMode = false, dialog = false;
};
// Visibility array: X GameUI.cpp:3 `g_MenuVisibilityArray = (UInt8*)0x011F308F`, indexed by menu
// type in InterfaceManager::IsMenuVisible (X GameUI.cpp:16-22). GameUI.cpp is not in the example
// source set, so the same array is read directly. Types: X GameUI.h:96 kMenuType_Loading (0x3EF),
// :98 kMenuType_Dialog (0x3F1). Menu mode: X Hooks_Gameplay.cpp:962 `CdeclCall<bool>(0x702360)`,
// what xNVSE itself evaluates every frame (also research nvse-plugin.md section 7, game status).
void read_menu_state(void* ctx) {
    auto* r = static_cast<MenuRead*>(ctx);
    const UInt8* visible = reinterpret_cast<const UInt8*>(0x011F308F);
    r->loading = visible[kMenuType_Loading] != 0;
    r->dialog = visible[kMenuType_Dialog] != 0;
    r->menuMode = CdeclCall<bool>(0x702360);
}

// Active Pip-Boy radio station (fallout_audio::FalloutRadio::CurrentPipboyStation @0x011DD42C):
// FORadioStation* -> +0x00 TESObjectREFR* stationRef, +0x14 uint8_t cStationPower (0..100).
void read_radio(void* ctx) {
    auto* r = static_cast<engine::RadioRead*>(ctx);
    void* st = *reinterpret_cast<void**>(0x011DD42C);
    r->ok = true;
    if (!st) return;
    TESObjectREFR* stationRef = *reinterpret_cast<TESObjectREFR**>(st);
    if (!is_type(stationRef, kFormType_TESObjectREFR)) return;
    const char* name = stationRef->GetTheName();
    if (!name || !name[0]) {
        if (stationRef->baseForm) name = stationRef->baseForm->GetTheName();
    }
    if (!name || !name[0]) return;
    if (!seh_copy_cstr(name, r->name, sizeof r->name) || !r->name[0]) return;
    const uint8_t pwr = *reinterpret_cast<const uint8_t*>(reinterpret_cast<const char*>(st) + 0x14);
    r->power = pwr > 100 ? 100 : static_cast<int32_t>(pwr);
    r->active = true;
}

void copy_name(const char* src, char* dst, size_t n) {
    if (!seh_copy_cstr(src, dst, n)) dst[0] = 0;
}

}  // namespace

// ---- shared with commands.cpp ---------------------------------------------------------------
namespace engine {

namespace {
void copy_worldspace(TESWorldSpace* ws, WorldRead* w) {
    if (!is_type(ws, kFormType_TESWorldSpace)) return;
    copy_name(ws->GetEditorID(), w->worldspace, sizeof w->worldspace);
    TESWorldSpace* parent = ws->parent;
    if (is_type(parent, kFormType_TESWorldSpace))
        copy_name(parent->GetEditorID(), w->parentWorldspace, sizeof w->parentWorldspace);
}
}  // namespace

// Cell and worldspace (high confidence): X GameObjects.h:145 TESObjectREFR::parentCell;
// X GameForms.h:3565 TESObjectCELL::worldSpace (@0xC0) and :3579 IsInterior() == (worldSpace == NULL);
// X GameForms.cpp:67-78 GetFullName: unnamed exterior cells inherit the worldspace name.
// EditorID: X GameForms.cpp:18-46 GetEditorID -> virtual GetName (worldspaces and cells keep
// their EDIDs at runtime: `cow`/`coc` resolve them; NVWM main.cpp:735 reads ws->GetName()).
// Parent worldspace: X GameForms.h:3678 TESWorldSpace `parent; // 070 confirmed`.
// Position: X GameObjects.h:142 posX/posY/posZ.
// Interiors leave worldspace empty here; see read_door_worldspace.
void read_world(void* ctx) {
    auto* w = static_cast<WorldRead*>(ctx);
    PlayerCharacter* p = player();
    if (!p) return;
    TESObjectCELL* cell = p->parentCell;
    if (!is_type(cell, kFormType_TESObjectCELL)) return;
    w->ok = true;
    w->interior = cell->IsInterior();
    w->pos[0] = p->posX;
    w->pos[1] = p->posY;
    w->pos[2] = p->posZ;
    w->rotZ = p->rotZ;

    copy_name(cell->GetTheName(), w->cell, sizeof w->cell);
    if (!w->cell[0]) copy_name(cell->GetEditorID(), w->cell, sizeof w->cell);
    copy_worldspace(cell->worldSpace, w);
}

// LOW confidence, separate fault bit: PlayerCharacter::lastExteriorDoor @0x604 (J GameObjects.h:945;
// xNVSE only has unk604 there) -> door->parentCell->worldSpace, every hop type-checked.
// Only called when the current cell has no worldspace (interior).
void read_door_worldspace(void* ctx) {
    auto* w = static_cast<WorldRead*>(ctx);
    PlayerCharacter* p = player();
    if (!p) return;
    auto* door = *reinterpret_cast<TESObjectREFR**>(reinterpret_cast<char*>(p) + 0x604);
    if (!is_type(door, kFormType_TESObjectREFR) || !is_type(door->parentCell, kFormType_TESObjectCELL)) return;
    copy_worldspace(door->parentCell->worldSpace, w);
    w->wsFromDoor = w->worldspace[0] != 0;
}

}  // namespace engine

// ---- NvseGame -------------------------------------------------------------------------------

bool NvseGame::onMainThread() const { return mainTid_ != 0 && GetCurrentThreadId() == mainTid_; }

bool NvseGame::guarded(uint32_t bit, const char* what, void (*fn)(void*), void* ctx) {
    if (disabled_ & bit) return false;
    unsigned long code = 0;
    if (seh_call(fn, ctx, &code)) return true;
    disabled_ |= bit;
    log_.info("reader '%s' faulted (exception 0x%08lX); disabled for this session", what, code);
    return false;
}

const char* NvseGame::blockedReason() {
    if (!onMainThread()) return "not on main thread";
    MenuRead m;
    if (!guarded(kMenu, "menu state", read_menu_state, &m)) return "menu state unreadable";
    if (m.loading) return "loading";
    if (m.menuMode || m.dialog) return "in menu";
    return nullptr;
}

void NvseGame::resolveInteriorWorldspace(engine::WorldRead& w) {
    if (!w.ok || !w.interior || w.worldspace[0]) return;
    engine::WorldRead d;  // separate buffer: a fault here cannot corrupt w
    if (guarded(kDoorWs, "last exterior door worldspace", engine::read_door_worldspace, &d) && d.wsFromDoor) {
        std::memcpy(w.worldspace, d.worldspace, sizeof w.worldspace);
        std::memcpy(w.parentWorldspace, d.parentWorldspace, sizeof w.parentWorldspace);
        w.wsFromDoor = true;
    }
}

void NvseGame::dropState(const char* why) {
    loaded_ = false;
    dcId_ = nvId_ = hourId_ = dayId_ = monthId_ = yearId_ = 0;
    location_[0] = '\0';
    locationRead_ = false;
    log_.debug("state dropped (%s)", why);
}

void NvseGame::setLocation(const engine::WorldRead& w, uint64_t nowMs) {
    // An interior's worldspace (from the last exterior door) is left out: [int] says enough.
    location_label(location_, sizeof location_, w.cell, w.interior, w.interior ? "" : w.worldspace, w.pos[0],
                   w.pos[1]);
    locationMs_ = nowMs;
    locationRead_ = true;
}

const char* NvseGame::location(uint64_t nowMs) {
    if (!loaded_ || !onMainThread() || !location_refresh_due(nowMs, locationMs_, locationRead_)) return location_;
    LARGE_INTEGER t0 = {}, t1 = {}, freq = {};
    QueryPerformanceCounter(&t0);
    engine::WorldRead w;
    const bool ok = guarded(kLocation, "location", engine::read_world, &w) && w.ok;
    if (ok) {
        setLocation(w, nowMs);
    } else {
        locationMs_ = nowMs;  // no cell (e.g. mid-load): keep the last label, retry after kLocationFreshMs
        locationRead_ = true;
    }
    QueryPerformanceCounter(&t1);
    QueryPerformanceFrequency(&freq);
    const long long us = freq.QuadPart > 0 ? ((t1.QuadPart - t0.QuadPart) * 1000000LL) / freq.QuadPart : 0;
    if (!locationCostLogged_ && ok) {
        locationCostLogged_ = true;
        log_.info("location: %s (read %lld us; re-read only for hitch/prof lines)", location_[0] ? location_ : "?",
                  us);
    } else if (us > 50 && !locationSlowLogged_) {
        locationSlowLogged_ = true;
        log_.info("location: a read took %lld us (> 50 us; logged once)", us);
    }
    return location_;
}

void NvseGame::scanGlobals() {
    GlobalScan s;
    if (!guarded(kScan, "globals scan", scan_globals, &s)) return;
    dcId_ = s.dc;
    nvId_ = s.nv;
    hourId_ = s.hour;
    dayId_ = s.day;
    monthId_ = s.month;
    yearId_ = s.year;
    log_.info("globals scan: %u globals, %s=%s, %s=%s", s.seen, kDcGlobal,
              dcId_ ? hex_form_id(dcId_).c_str() : "absent", kNvGlobal,
              nvId_ ? hex_form_id(nvId_).c_str() : "absent");
}

void NvseGame::onPostLoadGame(bool ok) {
    dropState("PostLoadGame");
    loaded_ = ok;
    firstSnapshotLogged_ = false;
    if (ok) scanGlobals();
}

void NvseGame::onNewGame() {
    dropState("NewGame");
    loaded_ = true;
    firstSnapshotLogged_ = false;
    scanGlobals();
}

void NvseGame::onPreLoadGame() { dropState("PreLoadGame"); }
void NvseGame::onExitToMainMenu() { dropState("ExitToMainMenu"); }

int NvseGame::ttwModIndex() {
    ModIndexRead r;
    if (!guarded(kModIndex, "mod index", read_ttw_index, &r)) return -1;
    return r.index == 0xFF ? -1 : static_cast<int>(r.index);
}

proto::SpikeSnapshot NvseGame::snapshot(int64_t frame, int64_t ms) {
    LARGE_INTEGER tStart = {}, tFreq = {};
    QueryPerformanceCounter(&tStart);
    QueryPerformanceFrequency(&tFreq);

    proto::SpikeSnapshot s;
    s.frame = frame;
    s.ms = ms;
    s.saveLoaded = loaded_;
    if (!loaded_ || !onMainThread()) return s;

    VitalsBundleRead v;
    if (guarded(kHealth, "vitals", read_vitals_bundle, &v) && v.ok) {
        if (std::isfinite(v.hp) && std::isfinite(v.hpMax) && v.hpMax > 0) {
            s.hp = v.hp;
            s.hpMax = v.hpMax;
        }
        if (std::isfinite(v.ap) && std::isfinite(v.apMax) && v.apMax > 0) {
            s.ap = v.ap;
            s.apMax = v.apMax;
        }
        if (std::isfinite(v.weight) && std::isfinite(v.carryMax) && v.carryMax > 0) {
            s.weight = v.weight;
            s.carryMax = v.carryMax;
        }
        if (std::isfinite(v.rads) && v.rads >= 0) s.rads = v.rads;
        if (v.level > 0) s.level = static_cast<int>(v.level);
        s.hardcore = v.hardcoreFlag != 0;
        if (!firstSnapshotLogged_) log_.debug("hardcore byte=%u dword@7BC=0x%08X", v.hardcoreFlag, v.hardcoreRaw);
        if (v.hardcoreFlag != 0) {
            if (std::isfinite(v.h2o) && v.h2o >= 0) s.h2o = v.h2o;
            if (std::isfinite(v.fod) && v.fod >= 0) s.fod = v.fod;
            if (std::isfinite(v.slp) && v.slp >= 0) s.slp = v.slp;
        }
        auto clampLimb = [](float x) {
            if (!std::isfinite(x)) return 100;
            return static_cast<int>(std::lround(x < 0 ? 0.0f : (x > 100.0f ? 100.0f : x)));
        };
        s.limbs = proto::LimbState{clampLimb(v.limbs[0]), clampLimb(v.limbs[1]), clampLimb(v.limbs[2]),
                                   clampLimb(v.limbs[3]), clampLimb(v.limbs[4]), clampLimb(v.limbs[5])};
        if (std::isfinite(v.dt) && v.dt >= 0) s.dt = v.dt;
        if (std::isfinite(v.dr) && v.dr >= 0) s.dr = v.dr;
        if (std::isfinite(v.karma)) s.karma = static_cast<int>(std::lround(v.karma));
        if (std::isfinite(v.xp) && v.xp >= 0) s.xp = static_cast<int>(std::lround(v.xp));
        if (v.activeQuest[0]) s.activeQuest = std::string(v.activeQuest);
    }

    GlobalBatch gb;
    gb.slots[0] = {dcId_, kDcGlobal};
    gb.slots[1] = {nvId_, kNvGlobal};
    gb.slots[2] = {hourId_, kHourGlobal};
    gb.slots[3] = {dayId_, kDayGlobal};
    gb.slots[4] = {monthId_, kMonthGlobal};
    gb.slots[5] = {yearId_, kYearGlobal};
    if (guarded(kGlobals, "globals", read_globals_batch, &gb)) {
        auto gInt = [&](size_t idx) -> std::optional<int> {
            const auto& sl = gb.slots[idx];
            if (sl.ok && std::isfinite(sl.value)) return static_cast<int>(std::lround(sl.value));
            return std::nullopt;
        };
        s.inDC = gInt(0);
        s.inNV = gInt(1);
        if (gb.slots[2].ok && std::isfinite(gb.slots[2].value)) {
            auto day = gInt(3);
            auto mon = gInt(4);
            auto yr = gInt(5);
            if (day && mon && yr && *day >= 1 && *day <= 31 && *mon >= 0 && *mon <= 11 && *yr > 0) {
                const int totalMin = static_cast<int>(std::lround(gb.slots[2].value * 60.0f));
                const int hh = ((totalMin / 60) % 24 + 24) % 24;
                const int mm = (totalMin % 60 + 60) % 60;
                char tb[32];
                std::snprintf(tb, sizeof tb, "%02d:%02d \xC2\xB7 %02d.%02d.%04d", hh, mm, *mon + 1, *day, *yr);
                s.gameTime = std::string(tb);
            }
        }
    }

    engine::InvSummaryRead sum;
    if (guarded(kSnapInv, "snapshot inv summary", engine::read_inv_summary, &sum) && sum.ok) {
        if (sum.capsSeen) s.caps = sum.caps;
        if (sum.equippedWeapon[0]) s.equippedWeapon = std::string(sum.equippedWeapon);
        if (sum.hasWeaponCond && std::isfinite(sum.weaponCond)) s.equippedWeaponCondition = sum.weaponCond;
        if (sum.weaponAmmo[0]) s.equippedWeaponAmmo = std::string(sum.weaponAmmo);
        if (sum.weaponAmmoCount >= 0) s.equippedWeaponAmmoCount = sum.weaponAmmoCount;
        if (sum.weaponClip >= 0) s.equippedWeaponClip = sum.weaponClip;
    }

    engine::WorldRead w;
    if (guarded(kWorld, "world", engine::read_world, &w) && w.ok) {
        resolveInteriorWorldspace(w);
        s.interior = w.interior;
        if (w.worldspace[0]) s.worldspace = std::string(w.worldspace);
        if (w.cell[0]) s.cell = std::string(w.cell);
        setLocation(w, GetTickCount64());
        if (std::isfinite(w.pos[0]) && std::isfinite(w.pos[1]) && std::isfinite(w.pos[2]))
            s.pos = std::array<float, 3>{w.pos[0], w.pos[1], w.pos[2]};
        if (std::isfinite(w.rotZ)) s.rotZ = w.rotZ;
    }

    engine::RadioRead rr;
    if (guarded(kRadio, "radio", read_radio, &rr) && rr.ok && rr.active && rr.name[0]) {
        s.radioStation = std::string(rr.name);
        s.radioPower = rr.power;
    }

    ColorRead c;
    if (guarded(kColors, "colors", read_colors, &c) && c.ok) {
        const bool changed = !colorsLogged_ || std::memcmp(c.raw, lastColorsRaw_, sizeof c.raw) != 0;
        bool plausible = true;
        for (UInt32 cv : c.raw) plausible = plausible && (cv & 0xFF) == 0xFF;
        if (changed) {
            log_.info("system colors raw (0xRRGGBBAA): %08X %08X %08X %08X %08X -> %s", c.raw[0], c.raw[1],
                      c.raw[2], c.raw[3], c.raw[4], plausible ? "reported" : "implausible alpha, reporting null");
            std::memcpy(lastColorsRaw_, c.raw, sizeof c.raw);
            colorsLogged_ = true;
        }
        if (plausible) {
            std::array<std::array<int, 3>, 5> out{};
            for (size_t i = 0; i < 5; ++i) out[i] = rgb_from_system_color(c.raw[i]);
            s.colors = out;
        }
    } else if (!colorsLogged_ && !c.mgr) {
        log_.info("system colors: manager singleton at 0x11D8A88 is null; reporting null");
        colorsLogged_ = true;
    }

    LARGE_INTEGER tEnd = {};
    QueryPerformanceCounter(&tEnd);
    if (tFreq.QuadPart > 0) {
        const int64_t us = ((tEnd.QuadPart - tStart.QuadPart) * 1000000LL) / tFreq.QuadPart;
        s.snapUs = us;
        if (us > 2000) log_.debug("slow snapshot: %lld us", static_cast<long long>(us));
    }

    if (!firstSnapshotLogged_) {
        firstSnapshotLogged_ = true;
        log_.info("first snapshot: snapUs=%s lvl=%s hp=%s/%s ap=%s/%s wg=%s/%s rads=%s quest=%s ws=%s%s cell=%s interior=%s",
                  s.snapUs ? std::to_string(*s.snapUs).c_str() : "null",
                  s.level ? std::to_string(*s.level).c_str() : "null",
                  s.hp ? std::to_string(*s.hp).c_str() : "null", s.hpMax ? std::to_string(*s.hpMax).c_str() : "null",
                  s.ap ? std::to_string(*s.ap).c_str() : "null", s.apMax ? std::to_string(*s.apMax).c_str() : "null",
                  s.weight ? std::to_string(*s.weight).c_str() : "null", s.carryMax ? std::to_string(*s.carryMax).c_str() : "null",
                  s.rads ? std::to_string(*s.rads).c_str() : "null",
                  s.activeQuest ? s.activeQuest->c_str() : "null",
                  s.worldspace ? s.worldspace->c_str() : "null",
                  w.wsFromDoor ? " (via last exterior door)" : "", s.cell ? s.cell->c_str() : "null",
                  s.interior ? (*s.interior ? "1" : "0") : "null");
    }
    return s;
}

}  // namespace ttwds::game
