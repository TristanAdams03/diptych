#include "proto/dispatcher.h"
#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <optional>
#include <string>
#include <utility>
#include "proto/messages.h"

namespace ttwds::proto {

using nlohmann::json;

static Inbound netReply(std::string reply) {
    Inbound in;
    in.route = Route::NetThread;
    in.reply = std::move(reply);
    return in;
}

static Inbound classifyParsed(const json& j, const ServerInfo& info, Subscription& sub) {
    if (!j.is_object()) return netReply(error_json("unknown type"));
    auto it = j.find("type");
    if (it == j.end() || !it->is_string()) return netReply(error_json("unknown type"));
    const std::string type = it->get<std::string>();

    if (type == "hello") return netReply(welcome_json(info));
    if (type == "ping") {
        json t = j.value("t", json(0));
        if (!t.is_number_integer()) t = 0;
        return netReply(json{{"type", "pong"}, {"t", t}}.dump());
    }
    if (type == "subscribe") {
        bool spike = false;
        auto tp = j.find("topics");
        if (tp != j.end() && tp->is_array())
            for (const auto& e : *tp)
                if (e.is_string() && e.get<std::string>() == "spike") spike = true;
        sub.spike = spike;
        auto r = j.find("rateHz");
        if (r != j.end() && r->is_number()) {
            double v = r->get<double>();
            sub.rateHz = static_cast<int>(std::clamp(v, 1.0, 10.0));
        }
        return netReply("");
    }
    if (type == "command") {
        auto id = j.find("id");
        auto name = j.find("name");
        if (id == j.end() || !id->is_string() || name == j.end() || !name->is_string())
            return netReply(error_json("bad command"));
        Inbound in;
        in.route = Route::MainThread;
        in.commandId = id->get<std::string>();
        in.commandName = name->get<std::string>();
        auto args = j.find("args");
        if (args != j.end() && args->is_object()) in.commandArgs = *args;
        return in;
    }
    return netReply(error_json("unknown type"));
}

Inbound classify(std::string_view text, const ServerInfo& info, Subscription& sub) {
    try {
        json j = json::parse(text.begin(), text.end());
        return classifyParsed(j, info, sub);
    } catch (const json::parse_error&) {
        return netReply(error_json("invalid json"));
    } catch (...) {
        return netReply(error_json("invalid json"));
    }
}

namespace {
// spike.setActiveQuest's formId: a hex string ("0001A2B3"), or a non-negative u32 JSON number that
// is turned into the same hex form. The game side parses and validates the digits.
bool form_id_arg(const json& args, std::string& out) {
    if (!args.is_object()) return false;
    auto f = args.find("formId");
    if (f == args.end()) return false;
    if (f->is_string()) {
        out = f->get<std::string>();
        return true;
    }
    if (f->is_number_integer()) {  // parsed JSON 5 is unsigned, a C++ literal int is signed
        if (!f->is_number_unsigned() && f->get<int64_t>() < 0) return false;
        const auto v = f->get<uint64_t>();
        if (v == 0 || v > 0xFFFFFFFFull) return false;
        char buf[9];
        std::snprintf(buf, sizeof buf, "%08X", static_cast<unsigned>(v));
        out = buf;
        return true;
    }
    return false;
}

// spike.setFrameCap's args: {"hz": number} sets the cap, {} / no args / "hz": null only reports.
bool frame_cap_arg(const json& args, std::optional<double>& out) {
    out.reset();
    if (args.is_null()) return true;
    if (!args.is_object()) return false;
    auto h = args.find("hz");
    if (h == args.end() || h->is_null()) return true;
    if (!h->is_number()) return false;
    out = h->get<double>();
    return true;
}

// spike.profile's args: {"on": bool, "mode": string, "thresholdMs" / "armMs" / "sampleMs": number},
// each optional (absent or null = keep); no args at all only reports. Types only: the game layer
// checks the values.
bool profile_args(const json& args, ProfileArgs& out) {
    out = ProfileArgs{};
    if (args.is_null()) return true;
    if (!args.is_object()) return false;
    if (auto o = args.find("on"); o != args.end() && !o->is_null()) {
        if (!o->is_boolean()) return false;
        out.on = o->get<bool>();
    }
    if (auto m = args.find("mode"); m != args.end() && !m->is_null()) {
        if (!m->is_string()) return false;
        out.mode = m->get<std::string>();
    }
    for (auto [key, field] : {std::pair{"thresholdMs", &out.thresholdMs}, std::pair{"armMs", &out.armMs},
                              std::pair{"sampleMs", &out.sampleMs}}) {
        auto v = args.find(key);
        if (v == args.end() || v->is_null()) continue;
        if (!v->is_number()) return false;
        *field = v->get<double>();
    }
    return true;
}

// spike.setAffinity's args: {"mask": integer | "0x80", "reapplyMs": number, "priority": string},
// each optional (absent or null = keep); no args at all only reports. Types only.
bool affinity_args(const json& args, AffinityArgs& out) {
    out = AffinityArgs{};
    if (args.is_null()) return true;
    if (!args.is_object()) return false;
    if (auto m = args.find("mask"); m != args.end() && !m->is_null()) {
        if (m->is_number_unsigned())
            out.mask = std::to_string(m->get<uint64_t>());
        else if (m->is_number_integer())
            out.mask = std::to_string(m->get<int64_t>());  // negative: refused as "bad mask"
        else if (m->is_string())
            out.mask = m->get<std::string>();
        else
            return false;  // a float, bool, ...
    }
    if (auto r = args.find("reapplyMs"); r != args.end() && !r->is_null()) {
        if (!r->is_number()) return false;
        out.reapplyMs = r->get<double>();
    }
    if (auto p = args.find("priority"); p != args.end() && !p->is_null()) {
        if (!p->is_string()) return false;
        out.priority = p->get<std::string>();
    }
    return true;
}

// spike.setTweak's args: {"name": string, "on": bool} switches one tweak; {} / no args / both null
// only reports. A name without on (or on without a name) is a bad command. Types only.
bool tweak_args(const json& args, TweakArgs& out) {
    out = TweakArgs{};
    if (args.is_null()) return true;
    if (!args.is_object()) return false;
    if (auto n = args.find("name"); n != args.end() && !n->is_null()) {
        if (!n->is_string()) return false;
        out.name = n->get<std::string>();
    }
    if (auto o = args.find("on"); o != args.end() && !o->is_null()) {
        if (!o->is_boolean()) return false;
        out.on = o->get<bool>();
    }
    return out.name.has_value() == out.on.has_value();
}
}  // namespace

std::string run_command(IGame& game, const std::string& id, const std::string& name, const json& args) {
    CommandResult r;
    try {
        const bool isEquipFirst = name == "spike.equipFirstWeapon";
        const bool isDumpWorld = name == "spike.dumpWorld";
        const bool isInventory = name == "spike.inventory";
        const bool isEquipItem = name == "spike.equipItem";
        const bool isCharacter = name == "spike.character";
        const bool isQuests = name == "spike.quests";
        const bool isAction = name == "spike.action";
        const bool isSetQuest = name == "spike.setActiveQuest";
        const bool isFrameCap = name == "spike.setFrameCap";
        const bool isProfile = name == "spike.profile";
        const bool isAffinity = name == "spike.setAffinity";
        const bool isTweak = name == "spike.setTweak";
        if (!isEquipFirst && !isDumpWorld && !isInventory && !isEquipItem && !isCharacter && !isQuests && !isAction &&
            !isSetQuest && !isFrameCap && !isProfile && !isAffinity && !isTweak) {
            r.error = "unknown command";
        } else if (isTweak) {
            // Before the save check, like setFrameCap: A/B runs switch in menus too.
            TweakArgs ta;
            if (!tweak_args(args, ta))
                r.error = "bad command";
            else
                r = game.setTweak(ta);
        } else if (isAffinity) {
            // Before the save check, like setFrameCap: the main thread runs in menus too.
            AffinityArgs aa;
            if (!affinity_args(args, aa))
                r.error = "bad command";
            else
                r = game.setAffinity(aa);
        } else if (isProfile) {
            // Before the save check, like setFrameCap: it measures menus and loading too.
            ProfileArgs pa;
            if (!profile_args(args, pa))
                r.error = "bad command";
            else
                r = game.profile(pa);
        } else if (isFrameCap) {
            // Before the save check: the pacer runs in menus and at the main menu too.
            std::optional<double> hz;
            if (!frame_cap_arg(args, hz))
                r.error = "bad command";
            else
                r = game.setFrameCap(hz);
        } else if (!game.saveLoaded()) {
            r.error = "no save loaded";
        } else if (isEquipFirst || isEquipItem || isAction || isSetQuest) {
            if (const char* blocked = game.blockedReason()) {
                r.error = blocked;
            } else if (isEquipFirst) {
                r = game.equipFirstWeapon();
            } else if (isEquipItem) {
                auto f = args.find("formId");
                if (!args.is_object() || f == args.end() || !f->is_string())
                    r.error = "bad command";
                else
                    r = game.equipItem(f->get<std::string>());
            } else if (isSetQuest) {
                std::string formId;
                if (!form_id_arg(args, formId))
                    r.error = "bad command";
                else
                    r = game.setActiveQuest(formId);
            } else {
                auto a = args.find("action");
                if (!args.is_object() || a == args.end() || !a->is_string())
                    r.error = "bad command";
                else
                    r = game.runAction(a->get<std::string>());
            }
        } else if (isInventory) {
            r = game.getInventory();
        } else if (isCharacter) {
            r = game.getCharacter();
        } else if (isQuests) {
            r = game.getQuests();
        } else {
            r = game.dumpWorld();
        }
    } catch (...) {
        r = CommandResult{};
        r.error = "internal error";
    }
    if (!r.ok && r.error.empty()) r.error = "failed";
    return result_json(id, r);
}

}  // namespace ttwds::proto
