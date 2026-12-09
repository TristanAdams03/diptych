#include "game/affinity.h"

#include <cctype>
#include <cmath>
#include <cstdio>

namespace ttwds::game {

namespace {

unsigned pct(uint64_t part, uint64_t total) {
    return total ? static_cast<unsigned>((part * 100 + total / 2) / total) : 0;
}

int hex_digit(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

}  // namespace

bool parse_cpu_mask(std::string_view text, uint32_t& out) {
    if (text.empty()) return false;
    uint64_t v = 0;
    if (text.size() > 2 && text[0] == '0' && (text[1] == 'x' || text[1] == 'X')) {
        const std::string_view digits = text.substr(2);
        if (digits.size() > 8) return false;
        for (char c : digits) {
            const int d = hex_digit(c);
            if (d < 0) return false;
            v = v * 16 + static_cast<uint64_t>(d);
        }
    } else {
        if (text.size() > 10) return false;
        for (char c : text) {
            if (c < '0' || c > '9') return false;
            v = v * 10 + static_cast<uint64_t>(c - '0');
        }
    }
    if (v > 0xFFFFFFFFull) return false;
    out = static_cast<uint32_t>(v);
    return true;
}

std::string cpu_mask_hex(uint32_t mask) {
    char b[16];
    std::snprintf(b, sizeof b, "0x%X", static_cast<unsigned>(mask));
    return b;
}

bool valid_reapply_ms(double ms) {
    return std::isfinite(ms) && ms >= kReapplyMinMs && ms <= kReapplyMaxMs && ms == std::floor(ms);
}

const char* thread_priority_name(ThreadPriority p) { return p == ThreadPriority::Highest ? "highest" : "normal"; }

bool parse_thread_priority(std::string_view s, ThreadPriority& out) {
    std::string v(s);
    for (auto& c : v) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    if (v == "normal") {
        out = ThreadPriority::Normal;
        return true;
    }
    if (v == "highest") {
        out = ThreadPriority::Highest;
        return true;
    }
    return false;
}

void CpuHistogram::add(uint32_t cpu, uint32_t mask) {
    ++frames;
    if (cpu < kMaxCpus)
        ++counts[cpu];
    else
        ++beyond;
    if (mask == 0) return;
    ++managedFrames;
    if (!cpu_in_mask(cpu, mask)) ++stolen;
}

std::string CpuHistogram::summary() const {
    if (frames == 0) return "";
    std::string out = " | cpu";
    for (uint32_t i = 0; i < kMaxCpus; ++i) {
        if (counts[i] == 0) continue;
        out += ' ' + std::to_string(i) + ':' + std::to_string(pct(counts[i], frames)) + '%';
    }
    if (beyond) out += " 8+:" + std::to_string(pct(beyond, frames)) + '%';
    if (managedFrames)
        out += " stolen=" + std::to_string(stolen) + " rewritten=" + std::to_string(rewrites);
    return out;
}

nlohmann::json affinity_status_json(const AffinityStatus& s) {
    return nlohmann::json{{"mask", s.mask},
                          {"maskHex", cpu_mask_hex(s.mask)},
                          {"managing", s.mask != 0},
                          {"reapplyMs", s.reapplyMs},
                          {"priority", thread_priority_name(s.priority)},
                          {"originalMask", s.originalMask},
                          {"iniMask", s.iniMask},
                          {"applies", s.applies},
                          {"failures", s.failures},
                          {"rewrites", s.rewrites},
                          {"cpu", s.cpu}};
}

proto::CommandResult affinity_command(IAffinityControl* a, const proto::AffinityArgs& args) {
    proto::CommandResult r;
    if (!a) {
        r.error = "affinity unavailable";
        return r;
    }
    AffinityChange c;
    if (args.mask) {
        uint32_t m = 0;
        if (!parse_cpu_mask(*args.mask, m)) {
            r.error = "bad mask";
            return r;
        }
        c.mask = m;
    }
    if (args.reapplyMs) {
        if (!valid_reapply_ms(*args.reapplyMs)) {
            r.error = "bad reapply";
            return r;
        }
        c.reapplyMs = static_cast<uint32_t>(*args.reapplyMs);
    }
    if (args.priority) {
        ThreadPriority p = ThreadPriority::Normal;
        if (!parse_thread_priority(*args.priority, p)) {
            r.error = "bad priority";
            return r;
        }
        c.priority = p;
    }
    if (const char* e = a->configure(c)) {
        r.error = e;
        return r;
    }
    r.ok = true;
    r.data = affinity_status_json(a->status());
    return r;
}

}  // namespace ttwds::game
