#include "../include/xxmivk_runtime.hpp"

#include <algorithm>
#include <array>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <sstream>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace {

inline uint64_t rotr64(uint64_t x, unsigned n) {
    return (x >> n) | (x << (64u - n));
}

inline uint64_t load64_le(const uint8_t* p) {
    uint64_t v = 0;
    std::memcpy(&v, p, sizeof(v));
    return v;
}

inline void blake2b_compress(
    std::array<uint64_t, 8>& h,
    const uint8_t block[128],
    uint64_t t0,
    uint64_t t1,
    bool last)
{
    static constexpr uint64_t IV[8] = {
        0x6a09e667f3bcc908ULL, 0xbb67ae8584caa73bULL,
        0x3c6ef372fe94f82bULL, 0xa54ff53a5f1d36f1ULL,
        0x510e527fade682d1ULL, 0x9b05688c2b3e6c1fULL,
        0x1f83d9abfb41bd6bULL, 0x5be0cd19137e2179ULL,
    };
    static constexpr uint8_t SIGMA[12][16] = {
        {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15},
        {14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3},
        {11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4},
        {7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8},
        {9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13},
        {2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9},
        {12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11},
        {13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10},
        {6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5},
        {10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0},
        {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15},
        {14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3},
    };

    std::array<uint64_t, 16> v{};
    std::array<uint64_t, 16> m{};
    for (int i = 0; i < 8; ++i) {
        v[i] = h[i];
        v[i + 8] = IV[i];
    }
    v[12] ^= t0;
    v[13] ^= t1;
    if (last) v[14] = ~v[14];

    for (int i = 0; i < 16; ++i) {
        m[i] = load64_le(block + i * 8);
    }

    auto G = [&](int a, int b, int c, int d, uint64_t x, uint64_t y) {
        v[a] = v[a] + v[b] + x;
        v[d] = rotr64(v[d] ^ v[a], 32);
        v[c] = v[c] + v[d];
        v[b] = rotr64(v[b] ^ v[c], 24);
        v[a] = v[a] + v[b] + y;
        v[d] = rotr64(v[d] ^ v[a], 16);
        v[c] = v[c] + v[d];
        v[b] = rotr64(v[b] ^ v[c], 63);
    };

    for (int r = 0; r < 12; ++r) {
        const auto* s = SIGMA[r];
        G(0, 4, 8, 12, m[s[0]], m[s[1]]);
        G(1, 5, 9, 13, m[s[2]], m[s[3]]);
        G(2, 6, 10, 14, m[s[4]], m[s[5]]);
        G(3, 7, 11, 15, m[s[6]], m[s[7]]);
        G(0, 5, 10, 15, m[s[8]], m[s[9]]);
        G(1, 6, 11, 12, m[s[10]], m[s[11]]);
        G(2, 7, 8, 13, m[s[12]], m[s[13]]);
        G(3, 4, 9, 14, m[s[14]], m[s[15]]);
    }

    for (int i = 0; i < 8; ++i) {
        h[i] ^= v[i] ^ v[i + 8];
    }
}

std::string json_escape(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 4);
    for (char c : s) {
        if (c == '"' || c == '\\') {
            out.push_back('\\');
            out.push_back(c);
        } else if (c == '\n') {
            out += "\\n";
        } else if (static_cast<unsigned char>(c) >= 0x20) {
            out.push_back(c);
        }
    }
    return out;
}

std::string json_unescape(const std::string& s) {
    std::string out;
    out.reserve(s.size());
    for (size_t i = 0; i < s.size(); ++i) {
        if (s[i] == '\\' && i + 1 < s.size()) {
            const char nxt = s[++i];
            switch (nxt) {
                case '/': out.push_back('/'); break;
                case '\\': out.push_back('\\'); break;
                case '"': out.push_back('"'); break;
                case 'n': out.push_back('\n'); break;
                case 'r': out.push_back('\r'); break;
                case 't': out.push_back('\t'); break;
                default: out.push_back(nxt); break;
            }
        } else {
            out.push_back(s[i]);
        }
    }
    return out;
}

// Minimal, zero-dependency parser for active_manifest.json:
// Extracts {"mod_id": "...", "path": "..."} objects inside "enabled_bundles": [...]
struct ManifestEntry {
    std::string mod_id;
    std::string path;
};

bool extract_json_string_field(const std::string& obj, const char* key, std::string& out) {
    const std::string pattern = std::string("\"") + key + "\"";
    size_t pos = obj.find(pattern);
    if (pos == std::string::npos) return false;
    pos = obj.find(':', pos + pattern.size());
    if (pos == std::string::npos) return false;
    pos = obj.find('"', pos + 1);
    if (pos == std::string::npos) return false;
    size_t end = pos + 1;
    while (end < obj.size()) {
        if (obj[end] == '\\' && end + 1 < obj.size()) {
            end += 2;
            continue;
        }
        if (obj[end] == '"') break;
        ++end;
    }
    if (end >= obj.size() || obj[end] != '"') return false;
    out = json_unescape(obj.substr(pos + 1, end - (pos + 1)));
    return true;
}

bool extract_json_int64_field(const std::string& obj, const char* key, int64_t& out) {
    const std::string pattern = std::string("\"") + key + "\"";
    size_t pos = obj.find(pattern);
    if (pos == std::string::npos) return false;
    pos = obj.find(':', pos + pattern.size());
    if (pos == std::string::npos) return false;
    ++pos;
    while (pos < obj.size() && (obj[pos] == ' ' || obj[pos] == '\t' || obj[pos] == '\n' || obj[pos] == '\r')) {
        ++pos;
    }
    if (pos >= obj.size()) return false;
    char* endptr = nullptr;
    const long long val = std::strtoll(obj.c_str() + pos, &endptr, 10);
    if (endptr == obj.c_str() + pos) return false;
    out = static_cast<int64_t>(val);
    return true;
}

std::vector<ManifestEntry> parse_manifest_bundles(const std::string& json_text) {
    std::vector<ManifestEntry> result;
    const size_t key_pos = json_text.find("\"enabled_bundles\"");
    if (key_pos == std::string::npos) return result;
    const size_t arr_start = json_text.find('[', key_pos);
    if (arr_start == std::string::npos) return result;
    const size_t arr_end = json_text.find(']', arr_start);
    if (arr_end == std::string::npos) return result;

    size_t cur = arr_start + 1;
    while (cur < arr_end) {
        size_t obj_start = json_text.find('{', cur);
        if (obj_start == std::string::npos || obj_start >= arr_end) break;
        size_t obj_end = json_text.find('}', obj_start);
        if (obj_end == std::string::npos || obj_end > arr_end) break;
        std::string obj = json_text.substr(obj_start, obj_end - obj_start + 1);
        ManifestEntry entry;
        if (extract_json_string_field(obj, "path", entry.path) ||
            extract_json_string_field(obj, "bundle_path", entry.path)) {
            extract_json_string_field(obj, "mod_id", entry.mod_id);
            result.push_back(std::move(entry));
        }
        cur = obj_end + 1;
    }
    return result;
}

std::string parent_dir(const std::string& path) {
    const size_t slash = path.find_last_of('/');
    if (slash == std::string::npos) return ".";
    if (slash == 0) return "/";
    return path.substr(0, slash);
}

} // namespace

uint64_t XxmiRuntime::blake2b_64(const uint8_t* data, size_t len) {
    static constexpr uint64_t IV0 = 0x6a09e667f3bcc908ULL;
    std::array<uint64_t, 8> h = {
        IV0 ^ 0x01010008ULL, // fanout=1, depth=1, digest_len=8
        0xbb67ae8584caa73bULL,
        0x3c6ef372fe94f82bULL,
        0xa54ff53a5f1d36f1ULL,
        0x510e527fade682d1ULL,
        0x9b05688c2b3e6c1fULL,
        0x1f83d9abfb41bd6bULL,
        0x5be0cd19137e2179ULL,
    };

    uint64_t t0 = 0;
    size_t offset = 0;
    while (len - offset > 128) {
        t0 += 128;
        blake2b_compress(h, data + offset, t0, 0, false);
        offset += 128;
    }

    uint8_t last_block[128] = {};
    const size_t rem = len - offset;
    if (rem > 0) {
        std::memcpy(last_block, data + offset, rem);
    }
    t0 += static_cast<uint64_t>(rem);
    blake2b_compress(h, last_block, t0, 0, true);
    return h[0];
}

XxmiRuntime::~XxmiRuntime() {
    unload_all();
}

void XxmiRuntime::unload_all() {
    std::lock_guard<std::mutex> lock(mu_);
    for (auto& b : bundles_) {
        if (b && b->mapped && b->mapped != MAP_FAILED) {
            ::munmap(b->mapped, b->mapped_size);
            b->mapped = nullptr;
        }
    }
    bundles_.clear();
    has_rules_.store(false, std::memory_order_release);
}

bool XxmiRuntime::map_and_verify_bundle(
    const std::string& mod_id,
    const std::string& bundle_path,
    LoadedBundle& out_bundle,
    std::string& out_error)
{
    int fd = ::open(bundle_path.c_str(), O_RDONLY);
    if (fd < 0) {
        out_error = "open failed: " + bundle_path + " (" + std::strerror(errno) + ")";
        return false;
    }

    struct stat st {};
    if (::fstat(fd, &st) != 0 || st.st_size < static_cast<off_t>(sizeof(XxmiVkHeader))) {
        ::close(fd);
        out_error = "invalid file size: " + bundle_path;
        return false;
    }

    const size_t fsize = static_cast<size_t>(st.st_size);
    void* mapped = ::mmap(nullptr, fsize, PROT_READ, MAP_PRIVATE, fd, 0);
    ::close(fd);
    if (mapped == MAP_FAILED) {
        out_error = "mmap failed: " + bundle_path;
        return false;
    }

    const auto* base = static_cast<const uint8_t*>(mapped);
    const auto* hdr = reinterpret_cast<const XxmiVkHeader*>(base);

    auto fail = [&](const std::string& msg) {
        ::munmap(mapped, fsize);
        out_error = msg;
        return false;
    };

    if (hdr->magic != XXMIVK_MAGIC) {
        return fail("bad magic in " + bundle_path);
    }
    if (hdr->version != XXMIVK_VERSION) {
        return fail("unsupported version in " + bundle_path);
    }

    auto check_range = [&](uint64_t off, uint64_t count, size_t elem_size) {
        if (off > fsize) return false;
        const uint64_t bytes = count * elem_size;
        return bytes <= (fsize - off);
    };

    if (!check_range(hdr->asset_table_offset, hdr->asset_count, sizeof(AssetEntry)) ||
        !check_range(hdr->var_table_offset, hdr->var_count, sizeof(VarEntry)) ||
        !check_range(hdr->rule_table_offset, hdr->rule_count, sizeof(RuleEntry)) ||
        !check_range(hdr->bytecode_offset, hdr->inst_count, sizeof(Instruction)) ||
        hdr->string_table_offset > hdr->payload_offset ||
        hdr->payload_offset > fsize) {
        return fail("table offset out of bounds in " + bundle_path);
    }

    const uint64_t computed = blake2b_64(
        base + sizeof(XxmiVkHeader), fsize - sizeof(XxmiVkHeader));
    if (computed != hdr->payload_checksum) {
        return fail("checksum mismatch in " + bundle_path);
    }

    const auto* assets = reinterpret_cast<const AssetEntry*>(base + hdr->asset_table_offset);
    for (uint32_t i = 0; i < hdr->asset_count; ++i) {
        if (static_cast<size_t>(assets[i].data_offset) + assets[i].data_size > fsize) {
            return fail("asset payload out of bounds in " + bundle_path);
        }
    }

    const auto* rules = reinterpret_cast<const RuleEntry*>(base + hdr->rule_table_offset);
    for (uint32_t i = 0; i < hdr->rule_count; ++i) {
        if (static_cast<uint64_t>(rules[i].bytecode_start) + rules[i].bytecode_len > hdr->inst_count) {
            return fail("rule bytecode out of bounds in " + bundle_path);
        }
    }

    out_bundle.mod_id = mod_id;
    out_bundle.path = bundle_path;
    out_bundle.mapped = mapped;
    out_bundle.mapped_size = fsize;
    out_bundle.header = hdr;
    out_bundle.assets = assets;
    out_bundle.vars = reinterpret_cast<const VarEntry*>(base + hdr->var_table_offset);
    out_bundle.rules = rules;
    out_bundle.insts = reinterpret_cast<const Instruction*>(base + hdr->bytecode_offset);
    out_bundle.strtab = reinterpret_cast<const char*>(base + hdr->string_table_offset);
    out_bundle.strtab_size = hdr->payload_offset - hdr->string_table_offset;
    out_bundle.var_count = hdr->var_count;
    if (hdr->var_count > 0) {
        out_bundle.var_values = std::make_unique<std::atomic<float>[]>(hdr->var_count);
        for (uint32_t i = 0; i < hdr->var_count; ++i) {
            out_bundle.var_values[i].store(out_bundle.vars[i].init_value, std::memory_order_relaxed);
        }
    }
    return true;
}

bool XxmiRuntime::load_single_bundle(
    const std::string& mod_id,
    const std::string& bundle_path,
    std::string& out_error)
{
    auto bundle = std::make_unique<LoadedBundle>();
    if (!map_and_verify_bundle(mod_id, bundle_path, *bundle, out_error)) {
        return false;
    }
    const bool bundle_has_rules = (bundle->header && bundle->header->rule_count > 0);
    std::lock_guard<std::mutex> lock(mu_);
    bundles_.push_back(std::move(bundle));
    if (bundle_has_rules) {
        has_rules_.store(true, std::memory_order_release);
    }
    return true;
}

bool XxmiRuntime::load_manifest(
    const std::string& manifest_path,
    std::vector<std::string>& out_warnings)
{
    out_warnings.clear();
    std::ifstream ifs(manifest_path);
    if (!ifs.is_open()) {
        out_warnings.push_back("manifest_not_found:" + manifest_path);
        return false;
    }
    std::ostringstream ss;
    ss << ifs.rdbuf();
    const std::string json_text = ss.str();
    const std::string base_dir = parent_dir(manifest_path);

    int64_t parsed_uid = -1;
    if (extract_json_int64_field(json_text, "launcher_uid", parsed_uid) && parsed_uid >= 0) {
        launcher_uid_.store(parsed_uid, std::memory_order_relaxed);
    } else {
        launcher_uid_.store(-1, std::memory_order_relaxed);
    }

    auto entries = parse_manifest_bundles(json_text);
    std::vector<std::unique_ptr<LoadedBundle>> next_bundles;
    bool any_rules = false;
    for (const auto& entry : entries) {
        std::string full_path = entry.path;
        if (!full_path.empty() && full_path[0] != '/') {
            full_path = base_dir + "/" + full_path;
        }
        auto b = std::make_unique<LoadedBundle>();
        std::string err;
        if (map_and_verify_bundle(entry.mod_id, full_path, *b, err)) {
            if (b->header && b->header->rule_count > 0) {
                any_rules = true;
            }
            next_bundles.push_back(std::move(b));
        } else {
            out_warnings.push_back(err);
        }
    }

    std::lock_guard<std::mutex> lock(mu_);
    for (auto& old_b : bundles_) {
        if (old_b && old_b->mapped && old_b->mapped != MAP_FAILED) {
            ::munmap(old_b->mapped, old_b->mapped_size);
            old_b->mapped = nullptr;
        }
    }
    bundles_ = std::move(next_bundles);
    has_rules_.store(any_rules, std::memory_order_release);
    return true;
}

bool XxmiRuntime::set_var(uint16_t bundle_idx, uint16_t var_id, float value) {
    std::lock_guard<std::mutex> lock(mu_);
    if (bundle_idx >= bundles_.size()) return false;
    auto& b = bundles_[bundle_idx];
    for (uint32_t i = 0; i < b->var_count; ++i) {
        if (b->vars[i].var_id == var_id) {
            b->var_values[i].store(value, std::memory_order_relaxed);
            return true;
        }
    }
    return false;
}

bool XxmiRuntime::get_var(uint16_t bundle_idx, uint16_t var_id, float& out_value) const {
    std::lock_guard<std::mutex> lock(mu_);
    if (bundle_idx >= bundles_.size()) return false;
    const auto& b = bundles_[bundle_idx];
    for (uint32_t i = 0; i < b->var_count; ++i) {
        if (b->vars[i].var_id == var_id) {
            out_value = b->var_values[i].load(std::memory_order_relaxed);
            return true;
        }
    }
    return false;
}

DrawEvalResult XxmiRuntime::evaluate_draw(
    uint64_t target_hash,
    uint32_t index_count,
    uint32_t first_index)
{
    draws_seen_.fetch_add(1, std::memory_order_relaxed);
    DrawEvalResult res{};
    if (!has_rules_.load(std::memory_order_acquire)) {
        return res;
    }

    std::lock_guard<std::mutex> lock(mu_);
    for (const auto& b : bundles_) {
        if (!b || !b->header) continue;
        const uint32_t rc = b->header->rule_count;
        for (uint32_t r = 0; r < rc; ++r) {
            const RuleEntry& rule = b->rules[r];
            if (rule.match_hash != target_hash) continue;
            if (rule.match_first_index >= 0 &&
                rule.match_first_index != static_cast<int32_t>(first_index)) {
                continue;
            }
            if (rule.match_index_count >= 0 &&
                rule.match_index_count != static_cast<int32_t>(index_count)) {
                continue;
            }

            res.matched = true;
            bool cond_flag = true;
            uint32_t sem_tex[4] = {0, 0, 0, 0};

            const uint32_t pc_begin = rule.bytecode_start;
            const uint32_t pc_end = rule.bytecode_start + rule.bytecode_len;
            uint32_t pc = pc_begin;
            uint32_t steps = 0;

            while (pc < pc_end && steps < 4096u) {
                ++steps;
                const Instruction& inst = b->insts[pc];
                switch (inst.op) {
                    case OpCode::CMP_VAR_EQ: {
                        float cur = 0.0f;
                        for (uint32_t vi = 0; vi < b->var_count; ++vi) {
                            if (b->vars[vi].var_id == inst.arg0) {
                                cur = b->var_values[vi].load(std::memory_order_relaxed);
                                break;
                            }
                        }
                        float rhs = 0.0f;
                        std::memcpy(&rhs, &inst.arg1, sizeof(rhs));
                        cond_flag = (std::fabs(cur - rhs) < 1e-4f);
                        ++pc;
                        break;
                    }
                    case OpCode::CMP_DRAW_TYPE: {
                        cond_flag = ((inst.arg0 & (2u | 4u)) != 0u);
                        ++pc;
                        break;
                    }
                    case OpCode::JMP_IF_FALSE: {
                        if (!cond_flag && inst.arg1 > 0u) {
                            pc += inst.arg1;
                        } else {
                            ++pc;
                        }
                        break;
                    }
                    case OpCode::JMP: {
                        if (inst.arg1 > 0u) {
                            pc += inst.arg1;
                        } else {
                            ++pc;
                        }
                        break;
                    }
                    case OpCode::SET_VAR: {
                        float val = 0.0f;
                        std::memcpy(&val, &inst.arg1, sizeof(val));
                        for (uint32_t vi = 0; vi < b->var_count; ++vi) {
                            if (b->vars[vi].var_id == inst.arg0) {
                                b->var_values[vi].store(val, std::memory_order_relaxed);
                                break;
                            }
                        }
                        ++pc;
                        break;
                    }
                    case OpCode::BIND_VB: {
                        if (inst.arg0 < 4u) {
                            res.override_vb_asset[inst.arg0] = inst.arg1;
                        }
                        ++pc;
                        break;
                    }
                    case OpCode::BIND_IB: {
                        res.override_ib_asset = inst.arg1;
                        ++pc;
                        break;
                    }
                    case OpCode::BIND_RAW_TEX: {
                        if (inst.arg0 < 8u) {
                            res.override_tex_asset[inst.arg0] = inst.arg1;
                        }
                        ++pc;
                        break;
                    }
                    case OpCode::STAGE_SEM_TEX: {
                        if (inst.arg0 < 4u) {
                            sem_tex[inst.arg0] = inst.arg1;
                        }
                        ++pc;
                        break;
                    }
                    case OpCode::APPLY_SEM_TEX: {
                        for (uint32_t s = 0; s < 4u; ++s) {
                            if (sem_tex[s] != 0u) {
                                res.override_tex_asset[s] = sem_tex[s];
                            }
                        }
                        ++pc;
                        break;
                    }
                    case OpCode::SKIP_DRAW: {
                        res.skip_draw = true;
                        ++pc;
                        break;
                    }
                    default:
                        ++pc;
                        break;
                }
            }
        }
    }

    if (res.matched) {
        draws_matched_.fetch_add(1, std::memory_order_relaxed);
        if (res.skip_draw) {
            draws_skipped_.fetch_add(1, std::memory_order_relaxed);
        }
    }
    return res;
}

RuntimeStats XxmiRuntime::get_stats() const {
    std::lock_guard<std::mutex> lock(mu_);
    RuntimeStats stats{};
    stats.loaded_bundles = static_cast<uint32_t>(bundles_.size());
    for (const auto& b : bundles_) {
        stats.total_assets += b->header->asset_count;
        stats.total_rules += b->header->rule_count;
        stats.total_vars += b->var_count;
    }
    stats.draws_seen = draws_seen_.load(std::memory_order_relaxed);
    stats.draws_matched = draws_matched_.load(std::memory_order_relaxed);
    stats.draws_skipped = draws_skipped_.load(std::memory_order_relaxed);
    stats.dispatches_seen = dispatches_seen_.load(std::memory_order_relaxed);
    return stats;
}

std::string XxmiRuntime::get_vars_json() const {
    std::lock_guard<std::mutex> lock(mu_);
    std::ostringstream oss;
    oss << "{\"vars\":[";
    bool first = true;
    for (size_t b_idx = 0; b_idx < bundles_.size(); ++b_idx) {
        const auto& b = bundles_[b_idx];
        for (uint32_t i = 0; i < b->var_count; ++i) {
            const VarEntry& ve = b->vars[i];
            std::string vname = "var_" + std::to_string(ve.var_id);
            if (ve.name_offset < b->strtab_size) {
                const char* raw = b->strtab + ve.name_offset;
                const size_t max_len = b->strtab_size - ve.name_offset;
                const size_t slen = ::strnlen(raw, max_len);
                if (slen > 0) vname.assign(raw, slen);
            }
            if (!first) oss << ",";
            first = false;
            oss << "{\"b\":" << b_idx
                << ",\"id\":" << ve.var_id
                << ",\"name\":\"" << json_escape(vname) << "\""
                << ",\"val\":" << b->var_values[i].load(std::memory_order_relaxed)
                << ",\"min\":" << ve.min_value
                << ",\"max\":" << ve.max_value
                << ",\"step\":" << ve.step_value
                << "}";
        }
    }
    oss << "]}";
    return oss.str();
}
