#include "core/kh2_commands.h"

#include <utility>

#include "core/command_args.h"
#include "core/common_commands.h"
#include "proto/envelope.h"

namespace diptych::core {

using nlohmann::json;

std::string run_kh2_command(IMemory& mem, bool supported, const std::string& id, const std::string& name,
                            const json& args, const LogRing* log, std::optional<WatchSet>* watch) {
    proto::CommandResult r;
    if (watch) watch->reset();
    try {
        const bool isProbe = name == "kh2.probe", isLog = name == "kh2.log", isWatch = name == "kh2.watch";
        if (!isProbe && !isLog && !isWatch) throw Fail{"unknown command"};
        if (!args.is_object()) throw Fail{"bad command"};
        if (isLog) {
            r = log_lines_result(log, kLogLines);
        } else {
            if (!supported) throw Fail{"unsupported build"};
            if (isWatch) {
                if (!watch) throw Fail{"internal error"};
                WatchSet w = parse_watch(args, mem.image_size());
                const size_t count = w.regions.size();
                *watch = std::move(w);
                r = {true, "", json{{"count", count}}};
            } else {
                r = probe_memory(mem, args);
            }
        }
    } catch (const Fail& f) {
        if (watch) watch->reset();
        r = {false, f.error, nullptr};
    } catch (...) {
        if (watch) watch->reset();
        r = {false, "internal error", nullptr};
    }
    return proto::result_json(id, r);
}

}  // namespace diptych::core
