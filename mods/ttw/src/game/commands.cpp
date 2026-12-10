// Spike commands and read-only telemetry readers on the main thread from MainGameLoop.
// Equip / action commands go through xNVSE console RunScriptLine2 (X PluginAPI.h:96-110).
#include <nlohmann/json.hpp>

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <unordered_map>

#include "game/engine.h"
#include "game/format.h"
#include "game/log.h"
#include "game/affinity.h"
#include "game/tweaks.h"
#include "game/pacer.h"
#include "game/profiler.h"
#include "game/readers.h"
#include "game/seh.h"

#include "nvse/GameAPI.h"
#include "nvse/GameBSExtraData.h"
#include "nvse/GameData.h"
#include "nvse/GameExtraData.h"
#include "nvse/GameForms.h"
#include "nvse/GameObjects.h"
#include "nvse/GameRTTI.h"
#include "nvse/PluginAPI.h"

namespace ttwds::game {

namespace engine {

namespace {
constexpr UInt32 kCapsFormId = 0x0000000F;

bool is_type(const TESForm* f, UInt8 type) { return f && f->typeID == type; }

bool entry_worn(ExtraContainerChanges::EntryData* e) {
    if (!e || !e->extendData) return false;
    uint32_t m = 0;
    for (auto x = e->extendData->Begin(); !x.End() && m < 4096; ++x, ++m) {
        ExtraDataList* xl = x.Get();
        if (xl && (xl->HasType(kExtraData_Worn) || xl->HasType(kExtraData_WornLeft))) return true;
    }
    return false;
}

SInt32 entry_count(ExtraContainerChanges::EntryData* e, TESContainer* base) {
    return e->countDelta + (base ? base->GetCountForForm(e->type) : 0);
}

bool list_worn(ExtraDataList* xl) {
    return xl && (xl->HasType(kExtraData_Worn) || xl->HasType(kExtraData_WornLeft));
}

float entry_health_pct(ExtraContainerChanges::EntryData* e, UInt32 maxHealth, bool preferWorn) {
    if (maxHealth == 0) return -1.0f;
    float fallback = -1.0f;
    if (e && e->extendData) {
        uint32_t m = 0;
        for (auto x = e->extendData->Begin(); !x.End() && m < 4096; ++x, ++m) {
            ExtraDataList* xl = x.Get();
            if (!xl || !xl->HasType(kExtraData_Health)) continue;
            auto* xh = static_cast<ExtraHealth*>(xl->GetByType(kExtraData_Health));
            if (!xh || !std::isfinite(xh->health)) continue;
            const float pct = std::clamp((xh->health / static_cast<float>(maxHealth)) * 100.0f, 0.0f, 100.0f);
            if (!preferWorn || list_worn(xl)) return pct;
            if (fallback < 0.0f) fallback = pct;
        }
    }
    return fallback >= 0.0f ? fallback : 100.0f;
}

int8_t entry_hotkey(ExtraContainerChanges::EntryData* e) {
    if (!e || !e->extendData) return 0;
    uint32_t m = 0;
    for (auto x = e->extendData->Begin(); !x.End() && m < 4096; ++x, ++m) {
        ExtraDataList* xl = x.Get();
        if (!xl || !xl->HasType(kExtraData_Hotkey)) continue;
        auto* hk = static_cast<ExtraHotkey*>(xl->GetByType(kExtraData_Hotkey));
        if (hk && hk->index < 8) return static_cast<int8_t>(hk->index + 1);
    }
    return 0;
}

int32_t count_ammo_in_list(ExtraContainerChanges::EntryDataList* list, TESContainer* base, TESForm* ammoForm) {
    if (!list || !ammoForm) return -1;
    uint32_t ids[64] = {};
    uint32_t idCount = 0;
    if (ammoForm->typeID == kFormType_TESAmmo) {
        ids[idCount++] = ammoForm->refID;
    } else if (ammoForm->typeID == kFormType_BGSListForm) {
        auto* fl = static_cast<BGSListForm*>(ammoForm);
        uint32_t ln = 0;
        for (auto it = fl->list.Begin(); !it.End() && ln < 64; ++it, ++ln) {
            TESForm* f = it.Get();
            if (f && idCount < 64) ids[idCount++] = f->refID;
        }
    }
    if (idCount == 0) return -1;
    int32_t sum = 0;
    uint32_t n = 0;
    for (auto it = list->Begin(); !it.End() && n < 4096; ++it, ++n) {
        ExtraContainerChanges::EntryData* e = it.Get();
        if (!e || !e->type || e->type->typeID != kFormType_TESAmmo) continue;
        for (uint32_t i = 0; i < idCount; ++i) {
            if (e->type->refID == ids[i]) {
                const SInt32 c = entry_count(e, base);
                if (c > 0) sum += c;
                break;
            }
        }
    }
    return sum;
}

int rep_axis_level(float ratio) {
    if (ratio >= 1.0f) return 3;
    if (ratio >= 0.5f) return 2;
    if (ratio >= 0.15f) return 1;
    return 0;
}

const char* rep_standing(float famePct, float infamyPct) {
    static constexpr const char* kTitles[16] = {
        "Neutral", "Accepted", "Liked", "Idolized",
        "Shunned", "Mixed", "Smiling Troublemaker", "Good Natured Rascal",
        "Hated", "Sneering Punk", "Unpredictable", "Dark Hero",
        "Vilified", "Merciful Thug", "Soft-Hearted Devil", "Wild Child",
    };
    const int f = rep_axis_level(famePct);
    const int i = rep_axis_level(infamyPct);
    return kTitles[i * 4 + f];
}
}  // namespace

// Lightweight 5Hz snapshot path: reads caps and currently equipped weapon summary only.
void read_inv_summary(void* ctx) {
    auto* r = static_cast<InvSummaryRead*>(ctx);
    PlayerCharacter* p = g_thePlayer ? *g_thePlayer : nullptr;
    if (!p || !p->extraDataList.HasType(kExtraData_ContainerChanges)) return;
    auto* xc = static_cast<ExtraContainerChanges*>(p->extraDataList.GetByType(kExtraData_ContainerChanges));
    ExtraContainerChanges::EntryDataList* list = xc ? xc->GetEntryDataList() : nullptr;
    if (!list) return;
    TESContainer* base = p->baseForm ? DYNAMIC_CAST(p->baseForm, TESForm, TESContainer) : nullptr;
    r->ok = true;

    TESObjectWEAP* equippedWeap = nullptr;
    uint32_t n = 0;
    for (auto it = list->Begin(); !it.End() && n < 4096; ++it, ++n) {
        ExtraContainerChanges::EntryData* e = it.Get();
        if (!e || !e->type) continue;
        if (e->type->refID == kCapsFormId) {
            const SInt32 count = entry_count(e, base);
            if (count > 0) {
                r->caps = count;
                r->capsSeen = true;
            }
            if (equippedWeap) break;
            continue;
        }
        if (equippedWeap) continue;
        if (e->type->typeID != kFormType_TESObjectWEAP) continue;
        auto* weap = static_cast<TESObjectWEAP*>(e->type);
        if (weap->IsNonPlayable() || !entry_worn(e) || entry_count(e, base) <= 0) continue;
        equippedWeap = weap;
        seh_copy_cstr(weap->GetTheName(), r->equippedWeapon, sizeof r->equippedWeapon);
        const float cond = entry_health_pct(e, weap->health.health, true);
        if (cond >= 0.0f) {
            r->hasWeaponCond = true;
            r->weaponCond = cond;
        }
        if (TESForm* ammo = weap->ammo.ammo) {
            seh_copy_cstr(ammo->GetTheName(), r->weaponAmmo, sizeof r->weaponAmmo);
            if (weap->clipRounds.clipRounds > 0)
                r->weaponClip = static_cast<int32_t>(weap->clipRounds.clipRounds);
        }
        if (r->capsSeen) break;
    }
    if (equippedWeap && equippedWeap->ammo.ammo) {
        r->weaponAmmoCount = count_ammo_in_list(list, base, equippedWeap->ammo.ammo);
    }
}

namespace {

// equipItem's lookup: walks the player's entry list only until `formId` is found and reads
// just what the equip console line needs (type, count, worn, name). No InventoryRead (~30 KB of
// per-category arrays), no per-item names/conditions/hotkeys for the rest of the bag.
struct InvLookupRead {
    uint32_t formId = 0;
    bool ok = false;     // the player's entry list was readable
    bool found = false;  // a playable weapon / armor / aid entry with count > 0
    bool isAid = false;
    bool isArmor = false;
    bool equipped = false;
    char name[96] = {};
};

void lookup_inventory_item(void* ctx) {
    auto* r = static_cast<InvLookupRead*>(ctx);
    PlayerCharacter* p = g_thePlayer ? *g_thePlayer : nullptr;
    if (!r->formId || !p || !p->extraDataList.HasType(kExtraData_ContainerChanges)) return;
    auto* xc = static_cast<ExtraContainerChanges*>(p->extraDataList.GetByType(kExtraData_ContainerChanges));
    ExtraContainerChanges::EntryDataList* list = xc ? xc->GetEntryDataList() : nullptr;
    if (!list) return;
    TESContainer* base = p->baseForm ? DYNAMIC_CAST(p->baseForm, TESForm, TESContainer) : nullptr;
    r->ok = true;

    uint32_t n = 0;
    for (auto it = list->Begin(); !it.End() && n < 4096; ++it, ++n) {
        ExtraContainerChanges::EntryData* e = it.Get();
        if (!e || !e->type || e->type->refID != r->formId) continue;
        if (entry_count(e, base) <= 0) continue;  // a stale zero-count entry; keep looking
        const UInt8 tid = e->type->typeID;
        const bool isWeap = tid == kFormType_TESObjectWEAP;
        const bool isArmor = tid == kFormType_TESObjectARMO;
        const bool isAid = tid == kFormType_AlchemyItem;
        if (!isWeap && !isArmor && !isAid) return;  // same refusal as read_inventory's target
        if (isWeap && static_cast<TESObjectWEAP*>(e->type)->IsNonPlayable()) return;
        if (isArmor && static_cast<TESObjectARMO*>(e->type)->bipedModel.IsNonPlayable()) return;
        if (!seh_copy_cstr(e->type->GetTheName(), r->name, sizeof r->name) || !r->name[0]) return;
        r->found = true;
        r->isAid = isAid;
        r->isArmor = isArmor;
        r->equipped = isArmor && entry_worn(e);  // only the armor toggle needs it
        return;
    }
}

// setActiveQuest's lookup: the quest by FormID (X GameAPI.cpp:198 LookupFormByID 0x4F9620),
// its TESQuest flags (bit 0 running, bit 1 completed, as read_quests) and its display name.
struct QuestLookupRead {
    uint32_t formId = 0;
    QuestTarget target;
    char name[96] = {};
};

void lookup_quest(void* ctx) {
    auto* r = static_cast<QuestLookupRead*>(ctx);
    if (!r->formId) return;
    TESForm* f = LookupFormByID(r->formId);
    if (!f) return;
    r->target.found = true;
    if (!is_type(f, kFormType_TESQuest)) return;
    auto* q = static_cast<TESQuest*>(f);
    r->target.isQuest = true;
    r->target.running = (q->flags & 1) != 0;
    r->target.completed = (q->flags & 2) != 0;
    seh_copy_cstr(q->fullName.name.m_data, r->name, sizeof r->name);
}

// Making a quest the active one. The console line "SetActiveQuest <hex>" compiles and runs
// "ok" through RunScriptLine2 yet left PlayerCharacter::quest unchanged on Thor (2026-12-09,
// 070009BE vs Blood Ties), so do what JIP LN's quest commands do instead
// (jip_fn_quest.h ClearActiveQuest / AddObjectiveTarget):
//   - PlayerCharacter+0x6B8 (X: `quest`, JIP: `activeQuest`) = the quest;
//   - rebuild the active quest's compass/map targets, PlayerCharacter+0x6C4 (JIP:
//     `questTargetList`; X leaves it in unk6C4), from the player's objective list (+0x6BC) with
//     TESQuest 0x60F110(targetList, objectiveList), the call JIP makes after it edits targets.
// The HUD compass and the Pip-Boy read both fields every frame, so nothing else needs a poke.
struct QuestApply {
    uint32_t formId = 0;
    bool applied = false;     // the quest was written and its targets rebuilt
    uint32_t activeAfter = 0; // PlayerCharacter::quest read back, 0 = none
};

void apply_active_quest(void* ctx) {
    auto* r = static_cast<QuestApply*>(ctx);
    PlayerCharacter* p = g_thePlayer ? *g_thePlayer : nullptr;
    if (!p || !r->formId) return;
    TESForm* f = LookupFormByID(r->formId);
    if (!is_type(f, kFormType_TESQuest)) return;
    auto* q = static_cast<TESQuest*>(f);
    using BuildTargetsFn = void(__thiscall*)(TESQuest*, void*, void*);
    static const BuildTargetsFn kBuildQuestTargets = reinterpret_cast<BuildTargetsFn>(0x60F110);
    void* targetList = reinterpret_cast<uint8_t*>(p) + 0x6C4;
    p->quest = q;
    kBuildQuestTargets(q, targetList, &p->questObjectiveList);
    r->applied = true;
    r->activeAfter = is_type(p->quest, kFormType_TESQuest) ? p->quest->refID : 0;
}

}  // namespace

void read_inventory(void* ctx) {
    auto* r = static_cast<InventoryRead*>(ctx);
    PlayerCharacter* p = g_thePlayer ? *g_thePlayer : nullptr;
    if (!p || !p->extraDataList.HasType(kExtraData_ContainerChanges)) return;
    auto* xc = static_cast<ExtraContainerChanges*>(p->extraDataList.GetByType(kExtraData_ContainerChanges));
    ExtraContainerChanges::EntryDataList* list = xc ? xc->GetEntryDataList() : nullptr;
    if (!list) return;
    TESContainer* base = p->baseForm ? DYNAMIC_CAST(p->baseForm, TESForm, TESContainer) : nullptr;
    r->ok = true;

    uint32_t n = 0;
    for (auto it = list->Begin(); !it.End() && n < 4096; ++it, ++n) {
        ExtraContainerChanges::EntryData* e = it.Get();
        ++r->entries;
        if (!e || !e->type) continue;
        const SInt32 count = entry_count(e, base);
        if (count <= 0) continue;

        if (e->type->refID == kCapsFormId) {
            r->caps = count;
            r->capsSeen = true;
            continue;
        }
        const UInt8 tid = e->type->typeID;
        const bool isWeap = tid == kFormType_TESObjectWEAP;
        const bool isArmor = tid == kFormType_TESObjectARMO;
        const bool isAid = tid == kFormType_AlchemyItem;
        const bool isAmmo = tid == kFormType_TESAmmo;
        const bool isMisc = tid == kFormType_TESObjectMISC;
        if (!isWeap && !isArmor && !isAid && !isAmmo && !isMisc) continue;
        if (isWeap && static_cast<TESObjectWEAP*>(e->type)->IsNonPlayable()) continue;
        if (isArmor && static_cast<TESObjectARMO*>(e->type)->bipedModel.IsNonPlayable()) continue;
        if (isAmmo && static_cast<TESAmmo*>(e->type)->IsNonPlayable()) continue;

        char nameBuf[96] = {};
        if (!seh_copy_cstr(e->type->GetTheName(), nameBuf, sizeof nameBuf) || !nameBuf[0]) continue;
        const bool worn = (isWeap || isArmor) && entry_worn(e);
        if (isWeap && worn && !r->equippedWeapon[0])
            std::memcpy(r->equippedWeapon, nameBuf, sizeof r->equippedWeapon);

        if (r->targetFormId && e->type->refID == r->targetFormId && (isWeap || isArmor || isAid)) {
            r->targetFound = true;
            r->targetIsAid = isAid;
            r->targetIsArmor = isArmor;
            r->targetEquipped = worn;
            std::memcpy(r->targetName, nameBuf, sizeof r->targetName);
        }

        const float dtVal = isArmor ? static_cast<TESObjectARMO*>(e->type)->damageThreshold : 0.0f;
        const float condVal = isWeap
                                  ? entry_health_pct(e, static_cast<TESObjectWEAP*>(e->type)->health.health, worn)
                                  : (isArmor ? entry_health_pct(e, static_cast<TESObjectARMO*>(e->type)->health.health, worn)
                                             : -1.0f);
        const int8_t hotkey = (isWeap || isArmor || isAid) ? entry_hotkey(e) : 0;
        auto append = [&](InvEntry* dst, uint32_t& len, uint32_t& total) {
            ++total;
            if (len >= kMaxInvItems) return;
            InvEntry& dstEntry = dst[len++];
            dstEntry.formId = e->type->refID;
            std::memcpy(dstEntry.name, nameBuf, sizeof dstEntry.name);
            dstEntry.count = count;
            dstEntry.equipped = worn;
            dstEntry.dt = std::isfinite(dtVal) && dtVal >= 0.0f ? dtVal : 0.0f;
            dstEntry.condition = condVal;
            dstEntry.hotkey = hotkey;
        };
        if (isWeap) append(r->weapons, r->weaponCount, r->weaponTotal);
        else if (isArmor) append(r->armor, r->armorCount, r->armorTotal);
        else if (isAid) append(r->aid, r->aidCount, r->aidTotal);
        else if (isAmmo) append(r->ammo, r->ammoCount, r->ammoTotal);
        else append(r->misc, r->miscCount, r->miscTotal);
    }
}

void read_character(void* ctx) {
    auto* r = static_cast<CharacterRead*>(ctx);
    PlayerCharacter* p = g_thePlayer ? *g_thePlayer : nullptr;
    if (!p) return;

    struct AvDef {
        UInt32 code;
        const char* label;
    };
    static constexpr AvDef kSpecialDefs[7] = {
        {eActorVal_Strength, "Strength"},         {eActorVal_Perception, "Perception"},
        {eActorVal_Endurance, "Endurance"},       {eActorVal_Charisma, "Charisma"},
        {eActorVal_Intelligence, "Intelligence"}, {eActorVal_Agility, "Agility"},
        {eActorVal_Luck, "Luck"},
    };
    static constexpr AvDef kSkillDefs[13] = {
        {eActorVal_Barter, "Barter"},             {eActorVal_EnergyWeapons, "Energy Weapons"},
        {eActorVal_Explosives, "Explosives"},     {eActorVal_Guns, "Guns"},
        {eActorVal_Lockpick, "Lockpick"},         {eActorVal_Medicine, "Medicine"},
        {eActorVal_MeleeWeapons, "Melee Weapons"},{eActorVal_Repair, "Repair"},
        {eActorVal_Science, "Science"},           {eActorVal_Sneak, "Sneak"},
        {eActorVal_Speech, "Speech"},             {eActorVal_Survival, "Survival"},
        {eActorVal_Unarmed, "Unarmed"},
    };
    for (size_t i = 0; i < 7; ++i) {
        r->special[i].name = kSpecialDefs[i].label;
        r->special[i].val = p->avOwner.Fn_03(kSpecialDefs[i].code);
        r->special[i].base = p->avOwner.Fn_08(kSpecialDefs[i].code);
    }
    for (size_t i = 0; i < 13; ++i) {
        r->skills[i].name = kSkillDefs[i].label;
        r->skills[i].val = p->avOwner.Fn_03(kSkillDefs[i].code);
        r->skills[i].base = p->avOwner.Fn_08(kSkillDefs[i].code);
    }
    if (DataHandler* dh = DataHandler::Get()) {
        uint32_t n = 0;
        for (auto it = dh->perkList.Begin(); !it.End() && n < 8192; ++it, ++n) {
            BGSPerk* perk = it.Get();
            if (!is_type(perk, kFormType_BGSPerk) || perk->data.isHidden) continue;
            const UInt8 rank = p->GetPerkRank(perk, false);
            if (rank == 0) continue;
            char pName[96] = {};
            if (!seh_copy_cstr(perk->fullName.name.m_data, pName, sizeof pName) || !pName[0]) continue;
            if (r->perkCount < kMaxPerks) {
                PerkEntry& pe = r->perks[r->perkCount++];
                std::memcpy(pe.name, pName, sizeof pe.name);
                pe.rank = rank;
                pe.isTrait = perk->data.isTrait != 0;
            }
        }
    }
    r->ok = true;
}

void read_quests(void* ctx) {
    auto* r = static_cast<QuestsRead*>(ctx);
    PlayerCharacter* p = g_thePlayer ? *g_thePlayer : nullptr;
    if (!p) return;

    if (is_type(p->quest, kFormType_TESQuest)) r->activeQuestId = p->quest->refID;

    uint32_t on = 0;
    for (auto it = p->questObjectiveList.Begin(); !it.End() && on < 4096; ++it, ++on) {
        BGSQuestObjective* obj = it.Get();
        if (!obj || !is_type(obj->quest, kFormType_TESQuest)) continue;
        const UInt32 mask = BGSQuestObjective::eQObjStatus_displayed | BGSQuestObjective::eQObjStatus_completed;
        if ((obj->status & mask) == 0) continue;
        char txt[160] = {};
        if (!seh_copy_cstr(obj->displayText.m_data, txt, sizeof txt) || !txt[0]) continue;
        if (r->objectiveCount < kMaxQuestObjectives) {
            ObjectiveEntry& oe = r->objectives[r->objectiveCount++];
            oe.questFormId = obj->quest->refID;
            oe.objId = obj->objectiveId;
            std::memcpy(oe.text, txt, sizeof oe.text);
            oe.completed = (obj->status & BGSQuestObjective::eQObjStatus_completed) != 0;
        }
    }

    auto hasObj = [&](uint32_t qid) {
        for (uint32_t i = 0; i < r->objectiveCount; ++i)
            if (r->objectives[i].questFormId == qid) return true;
        return false;
    };

    if (DataHandler* dh = DataHandler::Get()) {
        uint32_t qn = 0;
        for (auto it = dh->questList.Begin(); !it.End() && qn < 8192; ++it, ++qn) {
            TESQuest* q = it.Get();
            if (!is_type(q, kFormType_TESQuest)) continue;
            // Background dialogue/DLC controller quests also keep bit 0 set without objectives; filter
            // to the active tracked quest and quests that have surfaced objectives for the player.
            if (q->refID != r->activeQuestId && !hasObj(q->refID)) continue;
            const bool running = (q->flags & 1) != 0;
            const bool done = (q->flags & 2) != 0;
            char qName[96] = {};
            if (!seh_copy_cstr(q->fullName.name.m_data, qName, sizeof qName) || !qName[0]) continue;
            if (r->questCount < kMaxQuests) {
                QuestEntry& qe = r->quests[r->questCount++];
                qe.formId = q->refID;
                std::memcpy(qe.name, qName, sizeof qe.name);
                qe.running = running;
                qe.completed = done;
                qe.stage = q->currentStage;
            }
        }
    }
    r->ok = true;
}

// Faction reputations: DataHandler::reputationList + TESReputation::GetReputationPct @0x616A60.
void read_reputations(void* ctx) {
    auto* r = static_cast<ReputationRead*>(ctx);
    DataHandler* dh = DataHandler::Get();
    if (!dh) return;
    using RepPctFn = double(__thiscall*)(void*, UInt32);
    static const RepPctFn kGetRepPct = reinterpret_cast<RepPctFn>(0x616A60);
    r->ok = true;
    uint32_t n = 0;
    for (auto it = dh->reputationList.Begin(); !it.End() && n < 256; ++it, ++n) {
        TESForm* rep = reinterpret_cast<TESForm*>(it.Get());
        if (!is_type(rep, kFormType_TESReputation)) continue;
        const float fame = static_cast<float>(kGetRepPct(rep, 1));
        const float infamy = static_cast<float>(kGetRepPct(rep, 0));
        if (!std::isfinite(fame) || !std::isfinite(infamy)) continue;
        if (fame <= 0.001f && infamy <= 0.001f) continue;
        char rName[96] = {};
        if (!seh_copy_cstr(rep->GetTheName(), rName, sizeof rName) || !rName[0]) continue;
        if (r->count < kMaxReputations) {
            ReputationEntry& re = r->entries[r->count++];
            std::memcpy(re.name, rName, sizeof re.name);
            re.famePct = std::clamp(fame, 0.0f, 1.0f);
            re.infamyPct = std::clamp(infamy, 0.0f, 1.0f);
        }
    }
}

void read_map_markers(void* ctx) {
    auto* r = static_cast<MapMarkersRead*>(ctx);
    PlayerCharacter* p = g_thePlayer ? *g_thePlayer : nullptr;
    if (!p) return;
    TESObjectCELL* cell = p->parentCell;
    if (!is_type(cell, kFormType_TESObjectCELL)) return;
    TESWorldSpace* ws = cell->worldSpace;
    if (!is_type(ws, kFormType_TESWorldSpace)) {
        auto* door = *reinterpret_cast<TESObjectREFR**>(reinterpret_cast<char*>(p) + 0x604);
        if (is_type(door, kFormType_TESObjectREFR) && is_type(door->parentCell, kFormType_TESObjectCELL))
            ws = door->parentCell->worldSpace;
    }
    TESObjectCELL* targetCell = (is_type(ws, kFormType_TESWorldSpace) && is_type(ws->cell, kFormType_TESObjectCELL))
                                    ? ws->cell
                                    : cell;
    const float px = std::isfinite(p->posX) ? p->posX : 0.0f;
    const float py = std::isfinite(p->posY) ? p->posY : 0.0f;
    float dist2s[kMaxMapMarkers] = {};
    r->ok = true;
    uint32_t n = 0;
    for (auto it = targetCell->objectList.Begin(); !it.End() && n < 32768; ++it, ++n) {
        TESObjectREFR* ref = it.Get();
        if (!ref || !ref->baseForm || ref->baseForm->refID != 0x010) continue;
        if (!ref->extraDataList.HasType(kExtraData_MapMarker)) continue;
        auto* xm = static_cast<ExtraMapMarker*>(ref->extraDataList.GetByType(kExtraData_MapMarker));
        if (!xm || !xm->data) continue;
        const UInt16 flags = xm->data->flags;
        if ((flags & ExtraMapMarker::kFlag_Visible) == 0 || (flags & ExtraMapMarker::kFlag_Hidden) != 0) continue;
        char mName[96] = {};
        if (!seh_copy_cstr(xm->data->fullName.name.m_data, mName, sizeof mName) || !mName[0]) continue;
        if (is_internal_map_marker(mName)) continue;
        if (!std::isfinite(ref->posX) || !std::isfinite(ref->posY)) continue;
        const float dx = ref->posX - px;
        const float dy = ref->posY - py;
        const float d2 = dx * dx + dy * dy;
        uint32_t slot = 0;
        if (r->count < kMaxMapMarkers) {
            slot = r->count++;
        } else {
            uint32_t worst = 0;
            for (uint32_t j = 1; j < kMaxMapMarkers; ++j) {
                if (dist2s[j] > dist2s[worst]) worst = j;
            }
            if (d2 >= dist2s[worst]) continue;
            slot = worst;
        }
        MapMarkerEntry& me = r->markers[slot];
        std::memcpy(me.name, mName, sizeof me.name);
        me.type = xm->data->type;
        me.x = ref->posX;
        me.y = ref->posY;
        me.canTravel = (flags & ExtraMapMarker::kFlag_CanTravel) != 0;
        dist2s[slot] = d2;
    }
}

// X PluginAPI.h:96-110: RunScriptLine2(buf, callingRefr, suppressConsoleOutput) since
// console kVersion 3; RunScriptLine(buf, object) before. Both return success.
void run_console_line(void* ctx) {
    auto* r = static_cast<ConsoleRun*>(ctx);
    NVSEConsoleInterface* ci = r->console;
    if (!ci || !r->line) return;
    if (ci->version >= 3 && ci->RunScriptLine2) {
        r->used2 = true;
        r->result = ci->RunScriptLine2(r->line, nullptr, true);
    } else if (ci->RunScriptLine) {
        r->result = ci->RunScriptLine(r->line, nullptr);
    }
}

}  // namespace engine

namespace {
proto::CommandResult fail(const char* error) {
    proto::CommandResult r;
    r.error = error;
    return r;
}

bool ci_less(const char* a, const char* b) {
    while (*a && *b) {
        const unsigned char ca = static_cast<unsigned char>(std::tolower(static_cast<unsigned char>(*a)));
        const unsigned char cb = static_cast<unsigned char>(std::tolower(static_cast<unsigned char>(*b)));
        if (ca != cb) return ca < cb;
        ++a;
        ++b;
    }
    return static_cast<unsigned char>(*a) < static_cast<unsigned char>(*b);
}
}  // namespace

proto::CommandResult NvseGame::runEquipConsole(uint32_t formId, const char* name, const char* kind,
                                               bool includeKind, bool unequip, bool includeEquipped) {
    if (disabled_ & kConsole) return fail("console disabled after fault");
    const std::string line = unequip ? unequip_line(formId) : equip_line(formId);
    engine::ConsoleRun run;
    run.console = console_;
    run.line = line.c_str();
    if (!guarded(kConsole, "console", engine::run_console_line, &run)) {
        log_.info("equip: console faulted on '%s'; console commands disabled", line.c_str());
        return fail("console command faulted");
    }
    log_.info("equip: '%s' (%s) via %s -> %s", line.c_str(), name, run.used2 ? "RunScriptLine2" : "RunScriptLine",
              run.result ? "ok" : "failed");
    if (!run.result) return fail("console command failed");

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"formId", hex_form_id(formId)}, {"name", std::string(name)}};
    if (includeKind && kind) r.data["kind"] = kind;
    if (includeEquipped) r.data["equipped"] = !unequip;
    return r;
}

proto::CommandResult NvseGame::equipFirstWeapon() {
    if (!onMainThread()) return fail("not on main thread");
    if (!console_) return fail("console interface unavailable");

    engine::InventoryRead inv;
    if (!guarded(kInventory, "inventory", engine::read_inventory, &inv))
        return fail("inventory read failed");
    log_.debug("inventory: %u entries, %u weapons", inv.entries, inv.weaponTotal);
    for (uint32_t i = 0; i < inv.weaponCount; ++i) {
        if (!inv.weapons[i].equipped)
            return runEquipConsole(inv.weapons[i].formId, inv.weapons[i].name, "weapon", false, false, false);
    }
    return fail("no unequipped weapon");
}

proto::CommandResult NvseGame::getInventory() {
    if (!onMainThread()) return fail("not on main thread");
    engine::InventoryRead inv;
    if (!guarded(kInventory, "inventory", engine::read_inventory, &inv))
        return fail("inventory read failed");

    auto sortEquip = [](const engine::InvEntry* items, uint32_t count) {
        std::vector<const engine::InvEntry*> out;
        out.reserve(count);
        for (uint32_t i = 0; i < count; ++i) out.push_back(&items[i]);
        std::sort(out.begin(), out.end(), [](const auto* a, const auto* b) {
            if (a->equipped != b->equipped) return a->equipped > b->equipped;
            return ci_less(a->name, b->name);
        });
        return out;
    };
    auto sortName = [](const engine::InvEntry* items, uint32_t count) {
        std::vector<const engine::InvEntry*> out;
        out.reserve(count);
        for (uint32_t i = 0; i < count; ++i) out.push_back(&items[i]);
        std::sort(out.begin(), out.end(), [](const auto* a, const auto* b) { return ci_less(a->name, b->name); });
        return out;
    };

    auto addOptMeta = [](nlohmann::json& obj, const engine::InvEntry* e) {
        if (e->condition >= 0.0f) obj["condition"] = std::round(e->condition * 10.0f) / 10.0f;
        if (e->hotkey > 0) obj["hotkey"] = static_cast<int>(e->hotkey);
    };

    nlohmann::json wArr = nlohmann::json::array();
    for (const auto* e : sortEquip(inv.weapons, inv.weaponCount)) {
        nlohmann::json obj = {{"formId", hex_form_id(e->formId)}, {"name", std::string(e->name)},
                              {"equipped", e->equipped}, {"count", e->count}};
        addOptMeta(obj, e);
        wArr.push_back(std::move(obj));
    }
    nlohmann::json arArr = nlohmann::json::array();
    for (const auto* e : sortEquip(inv.armor, inv.armorCount)) {
        nlohmann::json obj = {{"formId", hex_form_id(e->formId)}, {"name", std::string(e->name)},
                              {"equipped", e->equipped}, {"count", e->count}, {"dt", e->dt}};
        addOptMeta(obj, e);
        arArr.push_back(std::move(obj));
    }
    nlohmann::json aArr = nlohmann::json::array();
    for (const auto* e : sortName(inv.aid, inv.aidCount)) {
        nlohmann::json obj = {{"formId", hex_form_id(e->formId)}, {"name", std::string(e->name)}, {"count", e->count}};
        if (e->hotkey > 0) obj["hotkey"] = static_cast<int>(e->hotkey);
        aArr.push_back(std::move(obj));
    }
    nlohmann::json amArr = nlohmann::json::array();
    for (const auto* e : sortName(inv.ammo, inv.ammoCount))
        amArr.push_back({{"formId", hex_form_id(e->formId)}, {"name", std::string(e->name)}, {"count", e->count}});
    nlohmann::json mArr = nlohmann::json::array();
    for (const auto* e : sortName(inv.misc, inv.miscCount))
        mArr.push_back({{"formId", hex_form_id(e->formId)}, {"name", std::string(e->name)}, {"count", e->count}});

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"weapons", std::move(wArr)}, {"armor", std::move(arArr)},
                            {"aid", std::move(aArr)},    {"ammo", std::move(amArr)},
                            {"misc", std::move(mArr)},   {"caps", inv.caps}};
    return r;
}

proto::CommandResult NvseGame::equipItem(const std::string& formIdHex) {
    if (!onMainThread()) return fail("not on main thread");
    if (!console_) return fail("console interface unavailable");
    uint32_t formId = 0;
    if (!parse_form_id(formIdHex, formId)) return fail("bad command");

    // Targeted walk, not read_inventory(): the full read cost a 41.5 ms tick on Thor for one
    // Doctor's Bag equip.
    engine::InvLookupRead item;
    item.formId = formId;
    if (!guarded(kInventory, "inventory", engine::lookup_inventory_item, &item))
        return fail("inventory read failed");
    if (!item.found) return fail("item not in inventory");
    if (item.isAid)
        return runEquipConsole(formId, item.name, "aid", true, false, false);
    if (item.isArmor)
        return runEquipConsole(formId, item.name, "armor", true, item.equipped, true);
    return runEquipConsole(formId, item.name, "weapon", true, false, true);
}

proto::CommandResult NvseGame::getCharacter() {
    if (!onMainThread()) return fail("not on main thread");
    engine::CharacterRead ch;
    if (!guarded(kChar, "character", engine::read_character, &ch) || !ch.ok)
        return fail("character read failed");

    auto arrOfStats = [](const engine::CharStatEntry* xs, size_t n) {
        nlohmann::json out = nlohmann::json::array();
        for (size_t i = 0; i < n; ++i) {
            const int v = std::isfinite(xs[i].val) ? static_cast<int>(std::lround(xs[i].val)) : 0;
            const int b = std::isfinite(xs[i].base) ? static_cast<int>(std::lround(xs[i].base)) : v;
            out.push_back({{"name", xs[i].name}, {"val", v}, {"base", b}});
        }
        return out;
    };
    std::vector<const engine::PerkEntry*> perks;
    perks.reserve(ch.perkCount);
    for (uint32_t i = 0; i < ch.perkCount; ++i) perks.push_back(&ch.perks[i]);
    std::sort(perks.begin(), perks.end(), [](const auto* a, const auto* b) {
        if (a->isTrait != b->isTrait) return a->isTrait < b->isTrait;
        return ci_less(a->name, b->name);
    });
    nlohmann::json pArr = nlohmann::json::array();
    for (const auto* pe : perks) {
        pArr.push_back({{"name", std::string(pe->name)},
                        {"rank", static_cast<int>(pe->rank)},
                        {"trait", pe->isTrait}});
    }

    nlohmann::json rArr = nlohmann::json::array();
    engine::ReputationRead rep;
    if (guarded(kRep, "reputations", engine::read_reputations, &rep) && rep.ok) {
        std::vector<const engine::ReputationEntry*> reps;
        reps.reserve(rep.count);
        for (uint32_t i = 0; i < rep.count; ++i) reps.push_back(&rep.entries[i]);
        std::sort(reps.begin(), reps.end(), [](const auto* a, const auto* b) { return ci_less(a->name, b->name); });
        for (const auto* re : reps) {
            rArr.push_back({{"name", std::string(re->name)},
                            {"famePct", std::round(re->famePct * 100.0f) / 100.0f},
                            {"infamyPct", std::round(re->infamyPct * 100.0f) / 100.0f},
                            {"standing", engine::rep_standing(re->famePct, re->infamyPct)}});
        }
    }

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"special", arrOfStats(ch.special, 7)},
                            {"skills", arrOfStats(ch.skills, 13)},
                            {"perks", std::move(pArr)},
                            {"reputations", std::move(rArr)}};
    return r;
}

proto::CommandResult NvseGame::getQuests() {
    if (!onMainThread()) return fail("not on main thread");
    engine::QuestsRead qr;
    if (!guarded(kQuests, "quests", engine::read_quests, &qr) || !qr.ok)
        return fail("quest read failed");

    std::unordered_map<uint32_t, std::vector<const engine::ObjectiveEntry*>> byQuest;
    for (uint32_t i = 0; i < qr.objectiveCount; ++i)
        byQuest[qr.objectives[i].questFormId].push_back(&qr.objectives[i]);

    std::vector<const engine::QuestEntry*> qs;
    qs.reserve(qr.questCount);
    for (uint32_t i = 0; i < qr.questCount; ++i) qs.push_back(&qr.quests[i]);
    std::sort(qs.begin(), qs.end(), [&](const auto* a, const auto* b) {
        const bool aCur = a->formId == qr.activeQuestId;
        const bool bCur = b->formId == qr.activeQuestId;
        if (aCur != bCur) return aCur > bCur;
        const bool aActive = a->running && !a->completed;
        const bool bActive = b->running && !b->completed;
        if (aActive != bActive) return aActive > bActive;
        return ci_less(a->name, b->name);
    });

    nlohmann::json qArr = nlohmann::json::array();
    for (const auto* q : qs) {
        nlohmann::json oArr = nlohmann::json::array();
        auto found = byQuest.find(q->formId);
        if (found != byQuest.end()) {
            for (const auto* oe : found->second) {
                oArr.push_back({{"id", oe->objId},
                                {"text", std::string(oe->text)},
                                {"completed", oe->completed}});
            }
        }
        qArr.push_back({{"formId", hex_form_id(q->formId)},
                        {"name", std::string(q->name)},
                        {"active", q->running && !q->completed},
                        {"completed", q->completed},
                        {"stage", static_cast<int>(q->stage)},
                        {"objectives", std::move(oArr)}});
    }

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"activeQuestId", qr.activeQuestId ? nlohmann::json(hex_form_id(qr.activeQuestId)) : nlohmann::json(nullptr)},
                            {"quests", std::move(qArr)}};
    return r;
}

proto::CommandResult NvseGame::runAction(const std::string& action) {
    if (!onMainThread()) return fail("not on main thread");
    if (!console_) return fail("console interface unavailable");
    if (disabled_ & kConsole) return fail("console disabled after fault");
    if (action != "quicksave") return fail("unknown action");

    engine::ConsoleRun run;
    run.console = console_;
    run.line = "Save DiptychQuick";
    if (!guarded(kConsole, "console", engine::run_console_line, &run)) {
        log_.info("action: console faulted on '%s'; console commands disabled", run.line);
        return fail("console command faulted");
    }
    log_.info("action: '%s' -> %s", run.line, run.result ? "ok" : "failed");
    if (!run.result) return fail("console command failed");

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"action", action}};
    return r;
}

proto::CommandResult NvseGame::setActiveQuest(const std::string& formIdHex) {
    if (!onMainThread()) return fail("not on main thread");
    uint32_t formId = 0;
    if (!parse_form_id(formIdHex, formId)) return fail("bad command");

    engine::QuestLookupRead q;
    q.formId = formId;
    if (!guarded(kQuests, "quests", engine::lookup_quest, &q)) return fail("quest read failed");
    if (const char* why = set_active_quest_error(q.target)) return fail(why);
    if (!q.name[0]) std::snprintf(q.name, sizeof q.name, "%s", hex_form_id(formId).c_str());

    // Own fault bit: a fault in the write/rebuild must not take the quest reader down with it.
    if (disabled_ & kSetQuest) return fail("quest switching disabled after fault");
    engine::QuestApply apply;
    apply.formId = formId;
    if (!guarded(kSetQuest, "set active quest", engine::apply_active_quest, &apply)) {
        log_.info("quest: faulted setting %s (%s); quest switching disabled", hex_form_id(formId).c_str(), q.name);
        return fail("quest switch faulted");
    }
    log_.info("quest: active %s (%s) -> %s, now %s", hex_form_id(formId).c_str(), q.name,
              apply.applied ? "applied" : "not applied", hex_form_id(apply.activeAfter).c_str());
    if (!apply.applied || apply.activeAfter != formId) return fail("quest switch did not take");

    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"formId", hex_form_id(formId)}, {"name", std::string(q.name)}};
    return r;
}

// spike.setFrameCap: no engine access at all, so it runs without a save, in menus and while loading.
proto::CommandResult NvseGame::setFrameCap(std::optional<double> hz) {
    if (!onMainThread()) return fail("not on main thread");
    if (!pacer_ || !applyFrameCap_) return fail("pacer unavailable");
    if (hz) {
        if (!valid_frame_cap(*hz)) return fail("bad frame cap");
        applyFrameCap_(*hz);
    }
    proto::CommandResult r;
    r.ok = true;
    r.data = frame_cap_json(*pacer_, iniFrameCapHz_);
    return r;
}

// spike.profile: like setFrameCap, no engine access; the sampler thread lives in profiler_win.cpp.
proto::CommandResult NvseGame::profile(const proto::ProfileArgs& args) {
    if (!onMainThread()) return fail("not on main thread");
    return profile_command(profiler_, args);
}

// spike.setAffinity: SetThreadAffinityMask / SetThreadPriority on GetCurrentThread(), which is why
// it must run here on the main thread (affinity_win.cpp).
proto::CommandResult NvseGame::setAffinity(const proto::AffinityArgs& args) {
    if (!onMainThread()) return fail("not on main thread");
    return affinity_command(affinity_, args);
}

// spike.setTweak: the patches are written from the main thread (tweaks_win.cpp).
proto::CommandResult NvseGame::setTweak(const proto::TweakArgs& args) {
    if (!onMainThread()) return fail("not on main thread");
    return tweak_command(tweaks_, args);
}

proto::CommandResult NvseGame::dumpWorld() {
    if (!onMainThread()) return fail("not on main thread");
    engine::WorldRead w;
    if (!guarded(kWorld, "world", engine::read_world, &w) || !w.ok) return fail("world read failed");
    resolveInteriorWorldspace(w);  // own fault bit: a fault there keeps this command working

    nlohmann::json mArr = nlohmann::json::array();
    engine::MapMarkersRead mr;
    if (guarded(kMarkers, "map markers", engine::read_map_markers, &mr) && mr.ok) {
        std::vector<const engine::MapMarkerEntry*> ms;
        ms.reserve(mr.count);
        for (uint32_t i = 0; i < mr.count; ++i) ms.push_back(&mr.markers[i]);
        auto dist2 = [&](const engine::MapMarkerEntry* e) {
            const float dx = e->x - w.pos[0], dy = e->y - w.pos[1];
            return dx * dx + dy * dy;
        };
        std::sort(ms.begin(), ms.end(), [&](const auto* a, const auto* b) { return dist2(a) < dist2(b); });
        for (const auto* me : ms) {
            mArr.push_back({{"name", std::string(me->name)},
                            {"type", static_cast<int>(me->type)},
                            {"x", me->x},
                            {"y", me->y},
                            {"canTravel", me->canTravel}});
        }
    }

    auto str = [](const char* s) { return s[0] ? nlohmann::json(std::string(s)) : nlohmann::json(nullptr); };
    proto::CommandResult r;
    r.ok = true;
    r.data = nlohmann::json{{"worldspace", str(w.worldspace)},
                            {"parentWorldspace", str(w.parentWorldspace)},
                            {"cell", str(w.cell)},
                            {"interior", w.interior},
                            {"pos", nlohmann::json::array({w.pos[0], w.pos[1], w.pos[2]})},
                            {"rotZ", w.rotZ},
                            {"markers", std::move(mArr)}};
    // Many KB with TTW's marker list: debug only, and not even serialized below debug.
    if (log_.level() >= LogLevel::Debug)
        log_.debug("dumpWorld: %s", r.data.dump(-1, ' ', false, nlohmann::json::error_handler_t::replace).c_str());
    return r;
}

}  // namespace ttwds::game
