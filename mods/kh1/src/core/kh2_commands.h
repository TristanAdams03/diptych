#pragma once
// KH2 WebSocket command dispatcher: kh2.probe, kh2.watch, kh2.log.
#include <optional>
#include <string>

#include <nlohmann/json.hpp>

#include "core/kh1_commands.h"
#include "core/kh1_fields.h"
#include "core/kh1_watch.h"
#include "core/log_ring.h"

namespace diptych::core {

std::string run_kh2_command(IMemory& mem, bool supported, const std::string& id, const std::string& name,
                            const nlohmann::json& args, const LogRing* log = nullptr,
                            std::optional<WatchSet>* watch = nullptr);

}  // namespace diptych::core
