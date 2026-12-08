#include "proto/pump.h"
#include <algorithm>
#include <cstring>
#include "proto/dispatcher.h"
#include "proto/messages.h"

namespace ttwds::proto {

bool is_heavy_command(const std::string& name) {
    return name == "spike.inventory" || name == "spike.character" || name == "spike.quests" ||
           name == "spike.dumpWorld";
}

void FramePump::tick(IGame& game, ITransport& net, int64_t ms, const CommandObserver& onCommand) {
    ++frame_;
    auto run = [&](const std::string& id, const std::string& name, const nlohmann::json& args) {
        std::string reply = run_command(game, id, name, args);
        if (onCommand) onCommand(id, name, reply);
        net.sendToAll(std::move(reply));
    };

    int rateHz = 0;
    const bool subscribed = net.hasSpikeSubscriber(rateHz);
    const int64_t period = 1000 / std::clamp(rateHz, 1, 10);
    bool pushNow = subscribed && (!pushed_ || ms - lastPush_ >= period);

    // blockedReason() reads engine menu state: asked at most once, and only with heavy work.
    int loadingState = -1;  // -1 unknown, 0 no, 1 yes
    auto loading = [&] {
        if (loadingState < 0) {
            const char* b = game.blockedReason();
            loadingState = (b && std::strcmp(b, "loading") == 0) ? 1 : 0;
        }
        return loadingState == 1;
    };

    int heavyBudget = pushNow ? 0 : kMaxHeavyPerFrame;
    if (pushNow && !deferred_.empty() && frame_ - deferred_.front().frame >= kHeavyStarveFrames && !loading()) {
        pushNow = false;  // starving heavy command wins this frame; the push runs next frame
        heavyBudget = kMaxHeavyPerFrame;
    }

    while (heavyBudget > 0 && !deferred_.empty() && !loading()) {
        Pending p = std::move(deferred_.front());
        deferred_.pop_front();
        --heavyBudget;
        run(p.id, p.name, p.args);
    }

    std::string id, name;
    nlohmann::json args;
    for (int i = 0; i < kMaxCommandsPerFrame && net.pollCommand(id, name, args); ++i) {
        if (!is_heavy_command(name)) {
            run(id, name, args);
        } else if (heavyBudget > 0 && deferred_.empty() && !loading()) {
            --heavyBudget;
            run(id, name, args);
        } else if (deferred_.size() < kMaxDeferred) {
            deferred_.push_back(Pending{std::move(id), std::move(name), std::move(args), frame_});
        } else {
            CommandResult busy;
            busy.error = "busy";
            std::string reply = result_json(id, busy);
            if (onCommand) onCommand(id, name, reply);
            net.sendToAll(std::move(reply));
        }
        id.clear();
        name.clear();
        args = nlohmann::json::object();
    }

    if (!pushNow) return;
    pushed_ = true;
    lastPush_ = ms;
    net.sendToAll(state_json(game.snapshot(frame_, ms)));
}

}  // namespace ttwds::proto
