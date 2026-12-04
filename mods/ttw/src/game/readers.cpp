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

// ---- actor values ---------------------------------------------------------------------------
struct AvPairRead {
    UInt32 curCode = 0, maxCode = 0;
    bool usePermMax = true;
    bool ok = false;
    float cur = 0, max = 0;
};
// X GameForms.h:1325 Fn_03 = GetActorValue (current), :1330 Fn_08 = GetPermanentActorValue
// (base + permanent modifiers = Pip-Boy max for HP/AP); carry max uses Fn_03 so temp buffs count.
void read_av_pair(void* ctx) {
    auto* r = static_cast<AvPairRead*>(ctx);
    PlayerCharacter* p = player();
    if (!p) return;
    r->cur = p->avOwner.Fn_03(r->curCode);
    r->max = r->usePermMax ? p->avOwner.Fn_08(r->maxCode) : p->avOwner.Fn_03(r->maxCode);
    r->ok = true;
}

struct AvSingleRead {
    UInt32 code = 0;
    bool ok = false;
    float value = 0;
};
void read_av_single(void* ctx) {
    auto* r = static_cast<AvSingleRead*>(ctx);
    PlayerCharacter* p = player();
    if (!p) return;
    r->value = p->avOwner.Fn_03(r->code);
    r->ok = true;
}

struct NeedsRead {
    bool ok = false;
    float h2o = 0, fod = 0, slp = 0;
};
// X GameAPI.h:378-380 eActorVal_Dehydration (73), Hunger (74), Sleepdeprevation (75).
void read_needs(void* ctx) {
    auto* r = static_cast<NeedsRead*>(ctx);
    PlayerCharacter* p = player();
    if (!p) return;
    r->h2o = p->avOwner.Fn_03(eActorVal_Dehydration);
    r->fod = p->avOwner.Fn_03(eActorVal_Hunger);
    r->slp = p->avOwner.Fn_03(eActorVal_Sleepdeprevation);
    r->ok = true;
}

struct LevelRead {
    bool ok = false;
    UInt16 level = 0;
};
// X GameForms.h:1332 Fn_0A = GetLevel (from ActorBase).
void read_level(void* ctx) {
    auto* r = static_cast<LevelRead*>(ctx);
    PlayerCharacter* p = player();
    if (!p) return;
    r->level = p->avOwner.Fn_0A();
    r->ok = true;
}

struct LimbsRead {
    bool ok = false;
    float cond[6] = {};
};
// X GameAPI.h:321-326 eActorVal_Head (25) .. eActorVal_RightLeg (30).
void read_limbs(void* ctx) {
    auto* r = static_cast<LimbsRead*>(ctx);
    PlayerCharacter* p = player();
    if (!p) return;
    for (UInt32 i = 0; i < 6; ++i) r->cond[i] = p->avOwner.Fn_03(eActorVal_Head + i);
    r->ok = true;
}

struct CombatStatsRead {
    bool ok = false;
    float dt = 0, dr = 0, karma = 0, xp = 0;
};
// X GameAPI.h:313, 318, 319, 381: DamageResistance (18), Karma (23), XP (24), Damagethreshold (76).
void read_combat_stats(void* ctx) {
    auto* r = static_cast<CombatStatsRead*>(ctx);
    PlayerCharacter* p = player();
    if (!p) return;
    r->dt = p->avOwner.Fn_03(eActorVal_Damagethreshold);
    r->dr = p->avOwner.Fn_03(eActorVal_DamageResistance);
    r->karma = p->avOwner.Fn_03(eActorVal_Karma);
    r->xp = p->avOwner.Fn_03(eActorVal_XP);
    r->ok = true;
}

// ---- hardcore -------------------------------------------------------------------------------
struct HardcoreRead {
    bool ok = false;
    UInt8 flag = 0;
    UInt32 raw = 0;
};
// X GameObjects.h:621 `bool isHardcore; // 7BC` (J GameObjects.h:1024 types it UInt32).
// We take the byte and log the dword for on-device verification.
void read_hardcore(void* ctx) {
    auto* r = static_cast<HardcoreRead*>(ctx);
    PlayerCharacter* p = player();
    if (!p) return;
    r->flag = static_cast<UInt8>(p->isHardcore);
    r->raw = *reinterpret_cast<const UInt32*>(reinterpret_cast<const char*>(p) + 0x7BC);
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

struct GlobalRead {
    UInt32 id = 0;
    const char* expect = nullptr;
    bool ok = false;
    float value = 0;
};
// Re-resolve by FormID every read (X GameAPI.cpp:198 LookupFormByID 0x4F9620), confirm it is
// still the same GLOB by type and EDID, then read TESGlobal::data (X GameForms.h:1785, @0x24).
void read_global(void* ctx) {
    auto* r = static_cast<GlobalRead*>(ctx);
    if (!r->id) return;
    TESForm* f = LookupFormByID(r->id);
    if (!is_type(f, kFormType_TESGlobal)) return;
    auto* g = static_cast<TESGlobal*>(f);
    if (!g->name.m_data || _stricmp(g->name.m_data, r->expect) != 0) return;
    r->value = g->data;
    r->ok = true;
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
    log_.debug("state dropped (%s)", why);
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
    proto::SpikeSnapshot s;
    s.frame = frame;
    s.ms = ms;
    s.saveLoaded = loaded_;
    if (!loaded_ || !onMainThread()) return s;

    auto readPair = [&](uint32_t bit, const char* what, UInt32 curCode, UInt32 maxCode, bool usePermMax,
                        std::optional<float>& outCur, std::optional<float>& outMax) {
        AvPairRead r{curCode, maxCode, usePermMax};
        if (guarded(bit, what, read_av_pair, &r) && r.ok && std::isfinite(r.cur) && std::isfinite(r.max) && r.max > 0) {
            outCur = r.cur;
            outMax = r.max;
        }
    };
    readPair(kHealth, "health", eActorVal_Health, eActorVal_Health, true, s.hp, s.hpMax);
    readPair(kAp, "ap", eActorVal_ActionPoints, eActorVal_ActionPoints, true, s.ap, s.apMax);
    readPair(kWeight, "weight", eActorVal_InventoryWeight, eActorVal_CarryWeight, false, s.weight, s.carryMax);

    AvSingleRead rads{eActorVal_RadLevel};
    if (guarded(kRads, "rads", read_av_single, &rads) && rads.ok && std::isfinite(rads.value) && rads.value >= 0) {
        s.rads = rads.value;
    }

    LevelRead lvl;
    if (guarded(kLevel, "level", read_level, &lvl) && lvl.ok && lvl.level > 0) {
        s.level = static_cast<int>(lvl.level);
    }

    HardcoreRead hc;
    if (guarded(kHardcore, "hardcore", read_hardcore, &hc) && hc.ok) {
        s.hardcore = hc.flag != 0;
        if (!firstSnapshotLogged_) log_.debug("hardcore byte=%u dword@7BC=0x%08X", hc.flag, hc.raw);
    }
    if (s.hardcore == true) {
        NeedsRead needs;
        if (guarded(kNeeds, "hardcore needs", read_needs, &needs) && needs.ok) {
            if (std::isfinite(needs.h2o) && needs.h2o >= 0) s.h2o = needs.h2o;
            if (std::isfinite(needs.fod) && needs.fod >= 0) s.fod = needs.fod;
            if (std::isfinite(needs.slp) && needs.slp >= 0) s.slp = needs.slp;
        }
    }

    auto globalFloat = [&](uint32_t id, const char* name) -> std::optional<float> {
        GlobalRead g;
        g.id = id;
        g.expect = name;
        if (id && guarded(kGlobals, "globals", read_global, &g) && g.ok && std::isfinite(g.value))
            return g.value;
        return std::nullopt;
    };
    auto global = [&](uint32_t id, const char* name) -> std::optional<int> {
        if (auto v = globalFloat(id, name)) return static_cast<int>(std::lround(*v));
        return std::nullopt;
    };
    s.inDC = global(dcId_, kDcGlobal);
    s.inNV = global(nvId_, kNvGlobal);

    LimbsRead limbs;
    if (guarded(kLimbs, "limbs", read_limbs, &limbs) && limbs.ok) {
        auto clampLimb = [](float v) {
            if (!std::isfinite(v)) return 100;
            return static_cast<int>(std::lround(v < 0 ? 0.0f : (v > 100.0f ? 100.0f : v)));
        };
        s.limbs = proto::LimbState{clampLimb(limbs.cond[0]), clampLimb(limbs.cond[1]),
                                   clampLimb(limbs.cond[2]), clampLimb(limbs.cond[3]),
                                   clampLimb(limbs.cond[4]), clampLimb(limbs.cond[5])};
    }

    CombatStatsRead cs;
    if (guarded(kStats, "combat stats", read_combat_stats, &cs) && cs.ok) {
        if (std::isfinite(cs.dt) && cs.dt >= 0) s.dt = cs.dt;
        if (std::isfinite(cs.dr) && cs.dr >= 0) s.dr = cs.dr;
        if (std::isfinite(cs.karma)) s.karma = static_cast<int>(std::lround(cs.karma));
        if (std::isfinite(cs.xp) && cs.xp >= 0) s.xp = static_cast<int>(std::lround(cs.xp));
    }

    if (auto hr = globalFloat(hourId_, kHourGlobal)) {
        auto day = global(dayId_, kDayGlobal);
        auto mon = global(monthId_, kMonthGlobal);
        auto yr = global(yearId_, kYearGlobal);
        if (day && mon && yr && *day >= 1 && *day <= 31 && *mon >= 0 && *mon <= 11 && *yr > 0) {
            const int totalMin = static_cast<int>(std::lround(*hr * 60.0f));
            const int hh = ((totalMin / 60) % 24 + 24) % 24;
            const int mm = (totalMin % 60 + 60) % 60;
            char tb[32];
            std::snprintf(tb, sizeof tb, "%02d:%02d \xC2\xB7 %02d.%02d.%04d", hh, mm, *mon + 1, *day, *yr);
            s.gameTime = std::string(tb);
        }
    }

    engine::InventoryRead inv;
    if (guarded(kSnapInv, "snapshot inventory", engine::read_inventory, &inv) && inv.ok) {
        if (inv.capsSeen) s.caps = inv.caps;
        if (inv.equippedWeapon[0]) s.equippedWeapon = std::string(inv.equippedWeapon);
    }

    engine::WorldRead w;
    if (guarded(kWorld, "world", engine::read_world, &w) && w.ok) {
        resolveInteriorWorldspace(w);
        s.interior = w.interior;
        if (w.worldspace[0]) s.worldspace = std::string(w.worldspace);
        if (w.cell[0]) s.cell = std::string(w.cell);
    }

    ColorRead c;
    if (guarded(kColors, "colors", read_colors, &c) && c.ok) {
        const bool changed = !colorsLogged_ || std::memcmp(c.raw, lastColorsRaw_, sizeof c.raw) != 0;
        bool plausible = true;
        for (UInt32 v : c.raw) plausible = plausible && (v & 0xFF) == 0xFF;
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

    if (!firstSnapshotLogged_) {
        firstSnapshotLogged_ = true;
        log_.info("first snapshot: lvl=%s hp=%s/%s ap=%s/%s wg=%s/%s rads=%s hardcore=%s inDC=%s inNV=%s ws=%s%s cell=%s interior=%s",
                  s.level ? std::to_string(*s.level).c_str() : "null",
                  s.hp ? std::to_string(*s.hp).c_str() : "null", s.hpMax ? std::to_string(*s.hpMax).c_str() : "null",
                  s.ap ? std::to_string(*s.ap).c_str() : "null", s.apMax ? std::to_string(*s.apMax).c_str() : "null",
                  s.weight ? std::to_string(*s.weight).c_str() : "null", s.carryMax ? std::to_string(*s.carryMax).c_str() : "null",
                  s.rads ? std::to_string(*s.rads).c_str() : "null",
                  s.hardcore ? (*s.hardcore ? "1" : "0") : "null", s.inDC ? std::to_string(*s.inDC).c_str() : "null",
                  s.inNV ? std::to_string(*s.inNV).c_str() : "null", s.worldspace ? s.worldspace->c_str() : "null",
                  w.wsFromDoor ? " (via last exterior door)" : "", s.cell ? s.cell->c_str() : "null",
                  s.interior ? (*s.interior ? "1" : "0") : "null");
    }
    return s;
}

}  // namespace ttwds::game
