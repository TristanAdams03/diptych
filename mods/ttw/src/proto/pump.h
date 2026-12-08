#pragma once
// The once-per-frame work of the kMessage_MainGameLoop handler, kept engine-free so it is
// unit-tested on Linux. Runs on the game main thread only.
#include <cstdint>
#include <deque>
#include <functional>
#include <string>
#include "proto/game_iface.h"

namespace ttwds::proto {

// What the pump needs from the network side (WsServer adapts to this).
class ITransport {
public:
    virtual ~ITransport() = default;
    virtual bool pollCommand(std::string& id, std::string& name) = 0;
    virtual bool pollCommand(std::string& id, std::string& name, nlohmann::json& args) {
        args = nlohmann::json::object();
        return pollCommand(id, name);
    }
    virtual void sendToAll(std::string text) = 0;
    virtual bool hasSpikeSubscriber(int& rateHz) = 0;
};

// Called after each command with (id, name, result frame).
using CommandObserver = std::function<void(const std::string&, const std::string&, const std::string&)>;

// Heavy read commands (spike.inventory / .character / .quests / .dumpWorld) walk large engine
// structures and build KB-sized replies, so they are budgeted to keep 60 FPS frames clean:
// - at most kMaxHeavyPerFrame per frame, and none on a frame that pushes a state snapshot;
// - none while the game is loading (IGame::blockedReason() == "loading"); they wait instead
//   of failing, and run once the load finishes;
// - a heavy command that waited kHeavyStarveFrames frames runs on the next push frame and
//   that push moves to the following frame (so a low frame rate with a 10 Hz subscriber,
//   where every frame is a push frame, cannot starve it);
// - at most kMaxDeferred wait; beyond that a heavy command is answered "busy".
// Light commands (equip, actions) are never deferred. Replies carry their id, so a light
// command may be answered before an earlier heavy one.
bool is_heavy_command(const std::string& name);

class FramePump {
public:
    static constexpr int kMaxCommandsPerFrame = 8;  // commands polled from the transport
    static constexpr int kMaxHeavyPerFrame = 1;
    static constexpr int kHeavyStarveFrames = 3;
    static constexpr size_t kMaxDeferred = 16;

    // 1. frame++  2. run deferred heavy commands within budget  3. poll up to 8 commands ->
    // run (or defer heavy) -> sendToAll  4. if a spike subscriber exists and
    // ms - lastPush >= 1000/rateHz: push state_json(snapshot).
    void tick(IGame& game, ITransport& net, int64_t ms, const CommandObserver& onCommand);
    int64_t frame() const { return frame_; }
    size_t deferred() const { return deferred_.size(); }
    // Next tick with a subscriber pushes immediately (used after a load).
    void resetPushClock() { pushed_ = false; }

private:
    struct Pending {
        std::string id, name;
        nlohmann::json args;
        int64_t frame = 0;  // frame it was deferred on
    };
    int64_t frame_ = 0;
    int64_t lastPush_ = 0;
    bool pushed_ = false;
    std::deque<Pending> deferred_;
};

}  // namespace ttwds::proto
