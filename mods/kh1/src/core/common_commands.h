#pragma once
// Shared memory-probe and log-snapshot command handlers used by game command dispatchers.
#include <cstddef>
#include <cstdint>
#include <limits>
#include <optional>
#include <utility>
#include <vector>

#include <nlohmann/json.hpp>

#include "core/command_args.h"
#include "core/kh1_fields.h"
#include "core/log_ring.h"
#include "proto/envelope.h"

namespace diptych::core {

inline proto::CommandResult probe_memory(IMemory& mem, const nlohmann::json& args) {
    const int64_t offset = int_arg(args, "offset", 0, std::numeric_limits<int64_t>::max());
    const int64_t length = int_arg(args, "length", 1, 256);
    const uint64_t size = mem.image_size();
    if (static_cast<uint64_t>(offset) >= size ||
        static_cast<uint64_t>(length) > size - static_cast<uint64_t>(offset)) {
        throw Fail{"out of range"};
    }
    std::optional<std::vector<uint8_t>> b;
    try {
        b = mem.bytes(static_cast<uintptr_t>(offset), static_cast<size_t>(length));
    } catch (...) {
    }
    if (!b || b->size() != static_cast<size_t>(length)) throw Fail{"out of range"};
    return {true, "", nlohmann::json{{"offset", offset}, {"hex", to_hex(*b)}}};
}

inline proto::CommandResult log_lines_result(const LogRing* log, size_t maxTailLines) {
    nlohmann::json lines = nlohmann::json::array();
    if (log) {
        for (auto& l : log->pinned()) lines.push_back(std::move(l));
        for (auto& l : log->last(maxTailLines)) lines.push_back(std::move(l));
    }
    return {true, "", nlohmann::json{{"lines", std::move(lines)}}};
}

}  // namespace diptych::core
