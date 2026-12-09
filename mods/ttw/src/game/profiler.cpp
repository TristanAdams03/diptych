#include "game/profiler.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <utility>

namespace ttwds::game {

namespace {

const std::string kUnknownName = "?";
const std::string kHostCallName = "host-call";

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
template <typename K>
std::vector<std::pair<K, uint64_t>> ranked(const std::unordered_map<K, uint64_t>& counts) {
    std::vector<std::pair<K, uint64_t>> v(counts.begin(), counts.end());
    std::sort(v.begin(), v.end(), [](const auto& a, const auto& b) {
        return a.second != b.second ? a.second > b.second : a.first < b.first;
    });
    return v;
}

unsigned pct(uint64_t part, uint64_t total) {
    return total ? static_cast<unsigned>((part * 100 + total / 2) / total) : 0;
}

std::string fmt_ms(uint64_t us) {
    const unsigned long long t10 = (us + 50) / 100;  // 0.1 ms
    char b[32];
    std::snprintf(b, sizeof b, "%llu.%llu", t10 / 10, t10 % 10);
    return b;
}

std::string hex8(uint32_t v) {
    char b[16];
    std::snprintf(b, sizeof b, "0x%08X", static_cast<unsigned>(v));
    return b;
}

}  // namespace

const char* prof_mode_name(ProfMode m) { return m == ProfMode::Continuous ? "continuous" : "hitch"; }

bool parse_prof_mode(std::string_view s, ProfMode& out) {
    if (s == "hitch") {
        out = ProfMode::Hitch;
        return true;
    }
    if (s == "continuous") {
        out = ProfMode::Continuous;
        return true;
    }
    return false;
}

std::string module_display_name(std::string_view fileName) {
    if (ends_with_ci(fileName, ".dll") || ends_with_ci(fileName, ".exe")) fileName.remove_suffix(4);
    return std::string(fileName);
}

void ModuleMap::set(std::vector<ModuleRange> modules, uint32_t exeBase, uint32_t textBegin, uint32_t textEnd) {
    std::sort(modules.begin(), modules.end(), [](const ModuleRange& a, const ModuleRange& b) { return a.base < b.base; });
    for (ModuleRange& m : modules)  // the exe's code is its .text
        if (m.base == exeBase && m.codeEnd == 0) {
            m.codeBegin = textBegin;
            m.codeEnd = textEnd;
        }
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
    if (base == kHostCallKey) return kHostCallName;
    auto it = std::lower_bound(mods_.begin(), mods_.end(), base,
                               [](const ModuleRange& m, uint32_t b) { return m.base < b; });
    return (it != mods_.end() && it->base == base) ? it->name : kUnknownName;
}

bool ModuleMap::inExe(uint32_t addr) const {
    return exeBase_ != 0 && baseOf(addr) == exeBase_;
}

bool ModuleMap::inCode(uint32_t addr) const {
    const int i = find(addr);
    if (i < 0) return false;
    const ModuleRange& m = mods_[static_cast<size_t>(i)];
    return m.codeEnd == 0 || (addr >= m.codeBegin && addr < m.codeEnd);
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

bool is_host_call(uint32_t eip, const ModuleMap& m) { return eip < kHostCallEipEnd || m.find(eip) < 0; }

void ProfAggregate::add(const ProfSample& s, const ModuleMap& m, bool detail) {
    ++samples_;
    suspendSumNs_ += s.suspendNs;
    if (s.suspendNs > suspendMaxNs_) suspendMaxNs_ = s.suspendNs;
    const uint32_t key = s.eip < kHostCallEipEnd ? kHostCallKey : m.baseOf(s.eip);
    if (key == 0) ++unknown_;
    ++modules_[key];
    if (!detail) return;
    ++eips_[s.eip];
    if (m.inExe(s.eip)) return;
    const uint32_t n = std::min<uint32_t>(s.nStack, kProfStackDwords);
    uint32_t exeCaller = 0, anyCaller = 0;
    for (uint32_t i = 0; i < n && (exeCaller == 0 || anyCaller == 0); ++i) {
        const uint32_t dw = s.stack[i];
        if (exeCaller == 0 && m.inExeText(dw)) exeCaller = dw;
        if (anyCaller == 0 && m.inCode(dw)) anyCaller = dw;
    }
    if (exeCaller != 0) ++callers_[exeCaller];
    if (is_host_call(s.eip, m)) ++hostCallers_[(static_cast<uint64_t>(anyCaller) << 32) | exeCaller];
}

void ProfAggregate::merge(const ProfAggregate& o) {
    samples_ += o.samples_;
    unknown_ += o.unknown_;
    suspendSumNs_ += o.suspendSumNs_;
    suspendMaxNs_ = std::max(suspendMaxNs_, o.suspendMaxNs_);
    for (const auto& [k, v] : o.modules_) modules_[k] += v;
    for (const auto& [k, v] : o.eips_) eips_[k] += v;
    for (const auto& [k, v] : o.callers_) callers_[k] += v;
    for (const auto& [k, v] : o.hostCallers_) hostCallers_[k] += v;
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
        if (!out.empty()) out += ' ';
        out += hex8(v[i].first) + "(" + std::to_string(v[i].second) + ")";
    }
    return out;
}

std::string ProfAggregate::topHostCallers(const ModuleMap& m, size_t n) const {
    std::string out;
    const auto v = ranked(hostCallers_);
    for (size_t i = 0; i < v.size() && i < n; ++i) {
        const auto any = static_cast<uint32_t>(v[i].first >> 32);
        const auto exe = static_cast<uint32_t>(v[i].first & 0xFFFFFFFFu);
        std::string e;
        if (any != 0 && any == exe)
            e = "exe:" + hex8(exe);  // the trampoline was entered straight from the game
        else
            e = (any ? m.label(any) : std::string("?")) + "/exe:" + (exe ? hex8(exe) : std::string("?"));
        if (!out.empty()) out += ' ';
        out += e + "(" + std::to_string(v[i].second) + ")";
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
// " | shares | eip ... | exe-caller ... | host-call ..." with empty parts left out.
std::string detail_tail(const ProfAggregate& a, const ModuleMap& m) {
    std::string out = " | " + a.moduleShares(m);
    const std::string eips = a.topEips(m);
    if (!eips.empty()) out += " | eip " + eips;
    const std::string callers = a.topExeCallers();
    if (!callers.empty()) out += " | exe-caller " + callers;
    const std::string host = a.topHostCallers(m);
    if (!host.empty()) out += " | host-call " + host;
    return out;
}
}  // namespace

std::string prof_frame_line(const ProfFrameInfo& f, const ProfAggregate& a, const ModuleMap& m) {
    char head[256];  // room for a 127-char location label
    std::snprintf(head, sizeof head, "prof: frame %sms n=%llu susp=%lluus pace=%lluus plugin=%lluus cell=%s",
                  fmt_ms(f.frameUs).c_str(), static_cast<unsigned long long>(a.samples()),
                  static_cast<unsigned long long>(a.avgSuspendUs()), static_cast<unsigned long long>(f.paceUs),
                  static_cast<unsigned long long>(f.pluginUs), (f.cell && f.cell[0]) ? f.cell : "?");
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

std::string prof_hitch_line(const char* reason, double armMs, uint32_t sampleMs, uint64_t frames, uint64_t slowFrames,
                            double thresholdMs, uint64_t sampledSlowFrames) {
    char b[192];
    std::snprintf(b, sizeof b, "prof (%s): hitch arm=%gms every %ums frames=%llu slow=%llu (>=%gms) sampled=%llu",
                  reason, armMs, static_cast<unsigned>(sampleMs), static_cast<unsigned long long>(frames),
                  static_cast<unsigned long long>(slowFrames), thresholdMs,
                  static_cast<unsigned long long>(sampledSlowFrames));
    return b;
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

bool valid_profile_arm(double ms) { return valid_profile_threshold(ms); }

bool valid_profile_sample(double ms) {
    return std::isfinite(ms) && ms >= 1.0 && ms <= static_cast<double>(kProfSampleMaxMs) && ms == std::floor(ms);
}

nlohmann::json profiler_status_json(const ProfilerStatus& s) {
    return nlohmann::json{{"on", s.on},
                          {"mode", prof_mode_name(s.mode)},
                          {"thresholdMs", s.thresholdMs},
                          {"armMs", s.armMs},
                          {"sampleMs", s.sampleMs},
                          {"samples", s.samples},
                          {"avgSuspendUs", s.avgSuspendUs},
                          {"maxSuspendUs", s.maxSuspendUs},
                          {"failures", s.failures},
                          {"intervalMs", s.intervalMs},
                          {"dropped", s.dropped}};
}

proto::CommandResult profile_command(IProfilerControl* p, const proto::ProfileArgs& args) {
    proto::CommandResult r;
    if (!p) {
        r.error = "profiler unavailable";
        return r;
    }
    ProfilerChange c;
    c.on = args.on;
    if (args.mode) {
        ProfMode m = ProfMode::Hitch;
        if (!parse_prof_mode(*args.mode, m)) {
            r.error = "bad mode";
            return r;
        }
        c.mode = m;
    }
    if (args.thresholdMs) {
        if (!valid_profile_threshold(*args.thresholdMs)) {
            r.error = "bad threshold";
            return r;
        }
        c.thresholdMs = *args.thresholdMs;
    }
    if (args.armMs) {
        if (!valid_profile_arm(*args.armMs)) {
            r.error = "bad arm";
            return r;
        }
        c.armMs = *args.armMs;
    }
    if (args.sampleMs) {
        if (!valid_profile_sample(*args.sampleMs)) {
            r.error = "bad sample interval";
            return r;
        }
        c.sampleMs = static_cast<uint32_t>(*args.sampleMs);
    }
    if (const char* e = p->configure(c)) {
        r.error = e;
        return r;
    }
    r.ok = true;
    r.data = profiler_status_json(p->status());
    return r;
}

}  // namespace ttwds::game
