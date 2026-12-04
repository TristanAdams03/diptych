#include "proto/dispatcher.h"
#include <algorithm>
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
        if (!isEquipFirst && !isDumpWorld && !isInventory && !isEquipItem && !isCharacter && !isQuests && !isAction) {
            r.error = "unknown command";
        } else if (!game.saveLoaded()) {
            r.error = "no save loaded";
        } else if (isEquipFirst || isEquipItem || isAction) {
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
