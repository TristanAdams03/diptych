#include "game/profiler.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <utility>

namespace ttwds::game {

namespace {

const std::string kUnknownName = "?";

bool ends_with_ci(std::string_view s, std::string_view suffix) {
    if (s.size() < suffix.size()) return false;
    for (size_t i = 0; i < suffix.size(); ++i) {
        const auto a = std::tolower(static_cast<unsigned char>(s[s.size() - suffix.size() + i]));
        const auto b = std::tolower(static_cast<unsigned char>(suffix[i]));
        if (a != b) return false;
    }
    return true;
}

// Entries of a count map, most frequent first, ties by key (deterministic lines and tests).
std::vector<std::pair<uint32_t, uint64_t>> ranked(const std::unordered_map<uint32_t, uint64_t>& counts) {
    std::vector<std::pair<uint32_t, uint64_t>> v(counts.begin(), counts.end());
    std::sort(v.begin(), v.end(), [](const auto& a, const auto& b) {
        return a.second != b.second ? a.second > b.second : a.first < b.first;
    });
    return v;
}

unsigned pct(uint64_t part, uint64_t total) {
    return total ? static_cast<unsigned>((part * 100 + total / 2) / total) : 0;
}

std::string fmt_frame_ms(uint64_t us) {
    const unsigned long long t10 = (us + 50) / 100;  // 0.1 ms
    char b[32];
    std::snprintf(b, sizeof b, "%llu.%llu", t10 / 10, t10 % 10);
    return b;
}

}  // namespace

std::string module_display_name(std::string_view fileName) {
    if (ends_with_ci(fileName, ".dll") || ends_with_ci(fileName, ".exe")) fileName.remove_suffix(4);
    return std::string(fileName);
}

void ModuleMap::set(std::vector<ModuleRange> modules, uint32_t exeBase, uint32_t textBegin, uint32_t textEnd) {
    std::sort(modules.begin(), modules.end(), [](const ModuleRange& a, const ModuleRange& b) { return a.base < b.base; });
    mods_ = std::move(modules);
    exeBase_ = exeBase;
    textBegin_ = textBegin;
    textEnd_ = textEnd;
}

int ModuleMap::find(uint32_t addr) const {
    auto it = std::upper_bound(mods_.begin(), mods_.end(), addr,
                               [](uint32_t a, const ModuleRange& m) { return a < m.base; });
    if (it == mods_.begin()) return -1;
    --it;
    if (addr - it->base >= it->size) return -1;
    return static_cast<int>(it - mods_.begin());
}

uint32_t ModuleMap::baseOf(uint32_t addr) const {
    const int i = find(addr);
    return i < 0 ? 0 : mods_[static_cast<size_t>(i)].base;
}

const std::string& ModuleMap::nameOfBase(uint32_t base) const {
    if (base == 0) return kUnknownName;
    auto it = std::lower_bound(mods_.begin(), mods_.end(), base,
                               [](const ModuleRange& m, uint32_t b) { return m.base < b; });
    return (it != mods_.end() && it->base == base) ? it->name : kUnknownName;
}

bool ModuleMap::inExe(uint32_t addr) const {
    return exeBase_ != 0 && baseOf(addr) == exeBase_;
}

std::string ModuleMap::label(uint32_t addr) const {
    char b[96];
    const int i = find(addr);
    if (i < 0) {
        std::snprintf(b, sizeof b, "?:0x%08X", static_cast<unsigned>(addr));
    } else {
        const ModuleRange& m = mods_[static_cast<size_t>(i)];
        if (m.base == exeBase_)
            std::snprintf(b, sizeof b, "%s:0x%08X", m.name.c_str(), static_cast<unsigned>(addr));
        else
            std::snprintf(b, sizeof b, "%s+0x%X", m.name.c_str(), static_cast<unsigned>(addr - m.base));
    }
    return b;
}

void ProfAggregate::add(const ProfSample& s, const ModuleMap& m, bool detail) {
    ++samples_;
    suspendSumNs_ += s.suspendNs;
    if (s.suspendNs > suspendMaxNs_) suspendMaxNs_ = s.suspendNs;
    const uint32_t base = m.baseOf(s.eip);
    if (base == 0) ++unknown_;
    ++modules_[base];
    if (!detail) return;
    ++eips_[s.eip];
    if (m.inExe(s.eip)) return;
    const uint32_t n = std::min<uint32_t>(s.nStack, kProfStackDwords);
    for (uint32_t i = 0; i < n; ++i) {
        if (m.inExeText(s.stack[i])) {
            ++callers_[s.stack[i]];
            break;
        }
    }
}

void ProfAggregate::merge(const ProfAggregate& o) {
    samples_ += o.samples_;
    unknown_ += o.unknown_;
    suspendSumNs_ += o.suspendSumNs_;
    suspendMaxNs_ = std::max(suspendMaxNs_, o.suspendMaxNs_);
    for (const auto& [k, v] : o.modules_) modules_[k] += v;
    for (const auto& [k, v] : o.eips_) eips_[k] += v;
    for (const auto& [k, v] : o.callers_) callers_[k] += v;
}

std::string ProfAggregate::moduleShares(const ModuleMap& m, size_t maxModules) const {
    std::string out;
    const auto v = ranked(modules_);
    uint64_t rest = 0;
    for (size_t i = 0; i < v.size(); ++i) {
        if (i >= maxModules) {
            rest += v[i].second;
            continue;
        }
        if (!out.empty()) out += ' ';
        out += m.nameOfBase(v[i].first);
        out += ' ';
        out += std::to_string(pct(v[i].second, samples_));
        out += '%';
    }
    if (rest) out += " other " + std::to_string(pct(rest, samples_)) + "%";
    return out;
}

std::string ProfAggregate::topEips(const ModuleMap& m, size_t n) const {
    std::string out;
    const auto v = ranked(eips_);
    for (size_t i = 0; i < v.size() && i < n; ++i) {
        if (!out.empty()) out += ' ';
        out += m.label(v[i].first) + "(" + std::to_string(v[i].second) + ")";
    }
    return out;
}

std::string ProfAggregate::topExeCallers(size_t n) const {
    std::string out;
    const auto v = ranked(callers_);
    for (size_t i = 0; i < v.size() && i < n; ++i) {
        char b[48];
        std::snprintf(b, sizeof b, "0x%08X(%llu)", static_cast<unsigned>(v[i].first),
                      static_cast<unsigned long long>(v[i].second));
        if (!out.empty()) out += ' ';
        out += b;
    }
    return out;
}

bool ProfLineBudget::take(uint64_t frameUs) {
    const bool major = frameUs >= kMajorUs;
    if (lines >= kMaxLines || (!major && minorLines >= kMaxMinorLines)) {
        ++dropped;
        return false;
    }
    ++lines;
    if (!major) ++minorLines;
    return true;
}

namespace {
// " | shares | eip ... | exe-caller ..." with empty parts left out.
std::string detail_tail(const ProfAggregate& a, const ModuleMap& m) {
    std::string out = " | " + a.moduleShares(m);
    const std::string eips = a.topEips(m);
    if (!eips.empty()) out += " | eip " + eips;
    const std::string callers = a.topExeCallers();
    if (!callers.empty()) out += " | exe-caller " + callers;
    return out;
}
}  // namespace

std::string prof_frame_line(uint64_t frameUs, const ProfAggregate& a, const ModuleMap& m) {
    char head[96];
    std::snprintf(head, sizeof head, "prof: frame %sms n=%llu susp=%lluus", fmt_frame_ms(frameUs).c_str(),
                  static_cast<unsigned long long>(a.samples()), static_cast<unsigned long long>(a.avgSuspendUs()));
    if (a.samples() == 0) return std::string(head) + " (no samples)";
    return head + detail_tail(a, m);
}

std::string prof_normal_line(const char* reason, uint64_t frames, const ProfAggregate& a, const ModuleMap& m) {
    char head[128];
    std::snprintf(head, sizeof head, "prof (%s): normal frames=%llu n=%llu susp=%lluus", reason,
                  static_cast<unsigned long long>(frames), static_cast<unsigned long long>(a.samples()),
                  static_cast<unsigned long long>(a.avgSuspendUs()));
    if (a.samples() == 0) return head;
    return std::string(head) + " | " + a.moduleShares(m);
}

std::string prof_slow_line(const char* reason, uint64_t frames, double thresholdMs, const ProfLineBudget& b,
                           const ProfAggregate& a, const ModuleMap& m) {
    char head[192];
    std::snprintf(head, sizeof head, "prof (%s): slow frames=%llu (>=%gms) n=%llu susp=%lluus lines=%u dropped=%u",
                  reason, static_cast<unsigned long long>(frames), thresholdMs,
                  static_cast<unsigned long long>(a.samples()), static_cast<unsigned long long>(a.avgSuspendUs()),
                  b.lines, b.dropped);
    if (a.samples() == 0) return head;
    return head + detail_tail(a, m);
}

bool valid_profile_threshold(double ms) {
    return std::isfinite(ms) && ms >= kProfThresholdMinMs && ms <= kProfThresholdMaxMs;
}

nlohmann::json profiler_status_json(const ProfilerStatus& s) {
    return nlohmann::json{{"on", s.on},
                          {"thresholdMs", s.thresholdMs},
                          {"samples", s.samples},
                          {"avgSuspendUs", s.avgSuspendUs},
                          {"maxSuspendUs", s.maxSuspendUs},
                          {"failures", s.failures},
                          {"intervalMs", s.intervalMs},
                          {"dropped", s.dropped}};
}

proto::CommandResult profile_command(IProfilerControl* p, std::optional<bool> on, std::optional<double> thresholdMs) {
    proto::CommandResult r;
    if (!p) {
        r.error = "profiler unavailable";
        return r;
    }
    if (thresholdMs && !valid_profile_threshold(*thresholdMs)) {
        r.error = "bad threshold";
        return r;
    }
    if (const char* e = p->configure(on, thresholdMs)) {
        r.error = e;
        return r;
    }
    r.ok = true;
    r.data = profiler_status_json(p->status());
    return r;
}

}  // namespace ttwds::game
