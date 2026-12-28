#include "../include/xxmi_converter.hpp"
#include "../include/xxmivk_format.hpp"
#include "../include/xxmivk_runtime.hpp"

#define BCDEC_STATIC
#define BCDEC_IMPLEMENTATION
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wunused-function"
#include "../third_party/bcdec.h"
#pragma GCC diagnostic pop

#include <algorithm>
#include <cctype>
#include <cerrno>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <unordered_map>
#include <vector>

namespace fs = std::filesystem;

namespace {

std::string to_lower(std::string s) {
    for (char& c : s) {
        c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    }
    return s;
}

std::string trim(const std::string& s) {
    size_t start = 0;
    while (start < s.size() && std::isspace(static_cast<unsigned char>(s[start]))) ++start;
    size_t end = s.size();
    while (end > start && std::isspace(static_cast<unsigned char>(s[end - 1]))) --end;
    return s.substr(start, end - start);
}

bool starts_with_ci(const std::string& s, const std::string& prefix) {
    if (s.size() < prefix.size()) return false;
    for (size_t i = 0; i < prefix.size(); ++i) {
        if (std::tolower(static_cast<unsigned char>(s[i])) !=
            std::tolower(static_cast<unsigned char>(prefix[i]))) {
            return false;
        }
    }
    return true;
}

uint32_t float_bits(float v) {
    uint32_t out = 0;
    std::memcpy(&out, &v, sizeof(out));
    return out;
}

uint32_t align16(uint32_t n) {
    return (n + 15u) & ~15u;
}

uint32_t read_u32_le(const uint8_t* p) {
    uint32_t v = 0;
    std::memcpy(&v, p, sizeof(v));
    return v;
}

bool read_file_bytes(const fs::path& p, std::vector<uint8_t>& out) {
    std::ifstream ifs(p, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) return false;
    const auto sz = ifs.tellg();
    if (sz < 0) return false;
    out.resize(static_cast<size_t>(sz));
    if (sz > 0) {
        ifs.seekg(0, std::ios::beg);
        if (!ifs.read(reinterpret_cast<char*>(out.data()), sz)) return false;
    }
    return true;
}

std::string normalize_rel_path(std::string rel) {
    for (char& c : rel) {
        if (c == '\\') c = '/';
    }
    return rel;
}

class StringTableBuilder {
public:
    StringTableBuilder() {
        buf_.push_back('\0');
        index_[""] = 0;
    }

    uint32_t add(const std::string& s) {
        auto it = index_.find(s);
        if (it != index_.end()) return it->second;
        const uint32_t off = static_cast<uint32_t>(buf_.size());
        buf_.insert(buf_.end(), s.begin(), s.end());
        buf_.push_back('\0');
        index_[s] = off;
        return off;
    }

    const std::vector<uint8_t>& bytes() const { return buf_; }

private:
    std::vector<uint8_t> buf_;
    std::unordered_map<std::string, uint32_t> index_;
};

struct IniSection {
    std::string name;
    fs::path ini_dir;
    std::vector<std::string> lines;
};

std::vector<IniSection> parse_ini_file(const fs::path& ini_path) {
    std::vector<IniSection> sections;
    std::ifstream ifs(ini_path);
    if (!ifs.is_open()) return sections;

    const fs::path ini_dir = ini_path.parent_path();
    std::string raw;
    bool has_cur = false;
    IniSection cur;
    cur.ini_dir = ini_dir;

    while (std::getline(ifs, raw)) {
        if (!raw.empty() && raw.back() == '\r') raw.pop_back();
        std::string s = trim(raw);
        if (s.empty() || s[0] == ';') continue;
        if (s.front() == '[' && s.back() == ']' && s.size() >= 2) {
            if (has_cur) {
                sections.push_back(std::move(cur));
            }
            cur = IniSection{};
            cur.name = trim(s.substr(1, s.size() - 2));
            cur.ini_dir = ini_dir;
            has_cur = true;
        } else if (has_cur) {
            cur.lines.push_back(std::move(s));
        }
    }
    if (has_cur) {
        sections.push_back(std::move(cur));
    }
    return sections;
}

bool is_disabled_path(const fs::path& root, const fs::path& p) {
    std::error_code ec;
    fs::path rel = fs::relative(p, root, ec);
    if (ec) rel = p;
    for (const auto& part : rel) {
        if (starts_with_ci(part.string(), "disabled")) {
            return true;
        }
    }
    return false;
}

enum class BcFormat {
    Unknown = 0,
    BC1,
    BC2,
    BC3,
    BC4,
    BC5,
    BC6H_UF16,
    BC6H_SF16,
    BC7,
    RGBA8,
};

struct DecodedDds {
    bool decoded = false;
    uint32_t width = 0;
    uint32_t height = 0;
    uint32_t vk_format = 0;
    std::vector<uint8_t> pixels;
    std::string warning;
};

DecodedDds decode_dds_bytes(const std::vector<uint8_t>& raw, const std::string& label) {
    DecodedDds out;
    if (raw.size() < 128 || std::memcmp(raw.data(), "DDS ", 4) != 0) {
        out.warning = "Invalid DDS header for " + label;
        return out;
    }

    const uint32_t height = read_u32_le(raw.data() + 12);
    const uint32_t width = read_u32_le(raw.data() + 16);
    if (width == 0 || height == 0 || width > 16384 || height > 16384) {
        out.warning = "Unsupported DDS dimensions for " + label;
        return out;
    }

    const uint32_t fourcc = read_u32_le(raw.data() + 84);
    char cc[5] = {};
    std::memcpy(cc, raw.data() + 84, 4);

    BcFormat fmt = BcFormat::Unknown;
    bool is_srgb = false;
    size_t data_offset = 128;

    if (std::memcmp(cc, "DX10", 4) == 0) {
        if (raw.size() < 148) {
            out.warning = "Truncated DX10 DDS header for " + label;
            return out;
        }
        data_offset = 148;
        const uint32_t dxgi = read_u32_le(raw.data() + 128);
        switch (dxgi) {
            case 28: fmt = BcFormat::RGBA8; is_srgb = false; break;
            case 29: fmt = BcFormat::RGBA8; is_srgb = true; break;
            case 70: case 71: fmt = BcFormat::BC1; is_srgb = false; break;
            case 72: fmt = BcFormat::BC1; is_srgb = true; break;
            case 73: case 74: fmt = BcFormat::BC2; is_srgb = false; break;
            case 75: fmt = BcFormat::BC2; is_srgb = true; break;
            case 76: case 77: fmt = BcFormat::BC3; is_srgb = false; break;
            case 78: fmt = BcFormat::BC3; is_srgb = true; break;
            case 79: case 80: case 81: fmt = BcFormat::BC4; break;
            case 82: case 83: case 84: fmt = BcFormat::BC5; break;
            case 94: case 95: fmt = BcFormat::BC6H_UF16; break;
            case 96: fmt = BcFormat::BC6H_SF16; break;
            case 97: case 98: fmt = BcFormat::BC7; is_srgb = false; break;
            case 99: fmt = BcFormat::BC7; is_srgb = true; break;
            default: break;
        }
    } else if (fourcc != 0) {
        if (std::memcmp(cc, "DXT1", 4) == 0) fmt = BcFormat::BC1;
        else if (std::memcmp(cc, "DXT3", 4) == 0) fmt = BcFormat::BC2;
        else if (std::memcmp(cc, "DXT5", 4) == 0) fmt = BcFormat::BC3;
        else if (std::memcmp(cc, "ATI1", 4) == 0 || std::memcmp(cc, "BC4U", 4) == 0 || std::memcmp(cc, "BC4S", 4) == 0) fmt = BcFormat::BC4;
        else if (std::memcmp(cc, "ATI2", 4) == 0 || std::memcmp(cc, "BC5U", 4) == 0 || std::memcmp(cc, "BC5S", 4) == 0) fmt = BcFormat::BC5;
    }

    if (fmt == BcFormat::Unknown) {
        out.warning = "Unsupported DDS FourCC/DXGI format for " + label;
        return out;
    }

    if (!is_srgb && (fmt == BcFormat::BC1 || fmt == BcFormat::BC2 || fmt == BcFormat::BC3 || fmt == BcFormat::BC7)) {
        const std::string low_label = to_lower(label);
        if (low_label.find("diffuse") != std::string::npos || low_label.find("albedo") != std::string::npos) {
            is_srgb = true;
        }
    }

    out.width = width;
    out.height = height;

    if (fmt == BcFormat::RGBA8) {
        const size_t needed = static_cast<size_t>(width) * height * 4;
        if (raw.size() < data_offset + needed) {
            out.warning = "Truncated RGBA8 DDS payload for " + label;
            return out;
        }
        out.pixels.assign(raw.begin() + static_cast<std::ptrdiff_t>(data_offset),
                          raw.begin() + static_cast<std::ptrdiff_t>(data_offset + needed));
        out.vk_format = is_srgb ? 43u : 37u;
        out.decoded = true;
        return out;
    }

    const uint32_t blocks_x = (width + 3u) / 4u;
    const uint32_t blocks_y = (height + 3u) / 4u;
    const size_t block_bytes = (fmt == BcFormat::BC1 || fmt == BcFormat::BC4) ? 8u : 16u;
    const size_t needed = static_cast<size_t>(blocks_x) * blocks_y * block_bytes;
    if (raw.size() < data_offset + needed) {
        out.warning = "Truncated BCn DDS payload for " + label;
        return out;
    }

    if (fmt == BcFormat::BC6H_UF16 || fmt == BcFormat::BC6H_SF16) {
        out.pixels.resize(static_cast<size_t>(width) * height * 8u);
        out.vk_format = 97u; // VK_FORMAT_R16G16B16A16_SFLOAT
        const int is_signed = (fmt == BcFormat::BC6H_SF16) ? 1 : 0;
        uint16_t block_rgb16[4 * 4 * 3];

        for (uint32_t by = 0; by < blocks_y; ++by) {
            for (uint32_t bx = 0; bx < blocks_x; ++bx) {
                const uint8_t* src = raw.data() + data_offset + (static_cast<size_t>(by) * blocks_x + bx) * block_bytes;
                bcdec_bc6h_half(src, block_rgb16, 4 * 3, is_signed);
                for (uint32_t py = 0; py < 4; ++py) {
                    const uint32_t y = by * 4 + py;
                    if (y >= height) break;
                    for (uint32_t px = 0; px < 4; ++px) {
                        const uint32_t x = bx * 4 + px;
                        if (x >= width) break;
                        const size_t sidx = (py * 4 + px) * 3;
                        uint16_t rgba16[4] = {
                            block_rgb16[sidx + 0],
                            block_rgb16[sidx + 1],
                            block_rgb16[sidx + 2],
                            0x3C00u, // 1.0 in IEEE 754 binary16
                        };
                        std::memcpy(
                            out.pixels.data() + (static_cast<size_t>(y) * width + x) * 8u,
                            rgba16,
                            8u);
                    }
                }
            }
        }
        out.decoded = true;
        return out;
    }

    // BC1..BC5, BC7 -> RGBA8
    out.pixels.resize(static_cast<size_t>(width) * height * 4u);
    out.vk_format = is_srgb ? 43u : 37u;
    uint8_t block_rgba[4 * 4 * 4];
    uint8_t block_r[4 * 4];
    uint8_t block_rg[4 * 4 * 2];

    for (uint32_t by = 0; by < blocks_y; ++by) {
        for (uint32_t bx = 0; bx < blocks_x; ++bx) {
            const uint8_t* src = raw.data() + data_offset + (static_cast<size_t>(by) * blocks_x + bx) * block_bytes;
            switch (fmt) {
                case BcFormat::BC1: bcdec_bc1(src, block_rgba, 16); break;
                case BcFormat::BC2: bcdec_bc2(src, block_rgba, 16); break;
                case BcFormat::BC3: bcdec_bc3(src, block_rgba, 16); break;
                case BcFormat::BC4:
                    bcdec_bc4(src, block_r, 4);
                    for (int i = 0; i < 16; ++i) {
                        block_rgba[i * 4 + 0] = block_r[i];
                        block_rgba[i * 4 + 1] = block_r[i];
                        block_rgba[i * 4 + 2] = block_r[i];
                        block_rgba[i * 4 + 3] = 255;
                    }
                    break;
                case BcFormat::BC5:
                    bcdec_bc5(src, block_rg, 8);
                    for (int i = 0; i < 16; ++i) {
                        block_rgba[i * 4 + 0] = block_rg[i * 2 + 0];
                        block_rgba[i * 4 + 1] = block_rg[i * 2 + 1];
                        block_rgba[i * 4 + 2] = 0;
                        block_rgba[i * 4 + 3] = 255;
                    }
                    break;
                case BcFormat::BC7: bcdec_bc7(src, block_rgba, 16); break;
                default: break;
            }

            for (uint32_t py = 0; py < 4; ++py) {
                const uint32_t y = by * 4 + py;
                if (y >= height) break;
                for (uint32_t px = 0; px < 4; ++px) {
                    const uint32_t x = bx * 4 + px;
                    if (x >= width) break;
                    std::memcpy(
                        out.pixels.data() + (static_cast<size_t>(y) * width + x) * 4u,
                        block_rgba + (py * 4 + px) * 4u,
                        4u);
                }
            }
        }
    }
    out.decoded = true;
    return out;
}

bool parse_float_strict(const std::string& s, float& out) {
    std::string t = trim(s);
    if (t.empty()) return false;
    char* end = nullptr;
    errno = 0;
    float v = std::strtof(t.c_str(), &end);
    if (errno != 0 || end == t.c_str() || *trim(end).c_str() != '\0') return false;
    out = v;
    return true;
}

bool parse_int_strict(const std::string& s, int32_t& out) {
    std::string t = trim(s);
    if (t.empty()) return false;
    char* end = nullptr;
    errno = 0;
    long v = std::strtol(t.c_str(), &end, 10);
    if (errno != 0 || end == t.c_str() || *trim(end).c_str() != '\0') return false;
    out = static_cast<int32_t>(v);
    return true;
}

bool parse_hex_u64(const std::string& s, uint64_t& out) {
    std::string t = trim(s);
    if (t.empty()) return false;
    char* end = nullptr;
    errno = 0;
    unsigned long long v = std::strtoull(t.c_str(), &end, 16);
    if (errno != 0 || end == t.c_str()) return false;
    out = static_cast<uint64_t>(v);
    return true;
}

struct AssetRecord {
    uint32_t asset_id = 0;
    AssetType type = AssetType::VertexBuffer;
    uint8_t mip_levels = 1;
    uint16_t vk_binding_hint = 0;
    uint32_t vk_format = 0;
    uint32_t width_or_stride = 0;
    uint32_t height_or_count = 0;
    uint32_t name_offset = 0;
    uint32_t data_offset = 0;
    uint32_t data_size = 0;
    std::vector<uint8_t> raw;
};

struct RuleRecord {
    uint64_t match_hash = 0;
    MatchTarget target = MatchTarget::VertexBuffer;
    uint8_t priority = 0;
    int32_t match_first_index = -1;
    int32_t match_index_count = -1;
    int32_t match_vertex_count = -1;
    uint32_t bytecode_start = 0;
    uint32_t bytecode_len = 0;
};

void downscale_rgba8_if_needed(
    std::vector<uint8_t>& pixels,
    uint32_t& width,
    uint32_t& height,
    uint32_t max_dim)
{
    if (max_dim == 0 || (width <= max_dim && height <= max_dim) || width == 0 || height == 0) {
        return;
    }
    const double scale = static_cast<double>(max_dim) / static_cast<double>(std::max(width, height));
    const uint32_t new_w = std::max<uint32_t>(1u, static_cast<uint32_t>(std::lround(width * scale)));
    const uint32_t new_h = std::max<uint32_t>(1u, static_cast<uint32_t>(std::lround(height * scale)));
    std::vector<uint8_t> dst(static_cast<size_t>(new_w) * new_h * 4u);

    for (uint32_t y = 0; y < new_h; ++y) {
        const float src_y = (static_cast<float>(y) + 0.5f) * static_cast<float>(height) / static_cast<float>(new_h) - 0.5f;
        const uint32_t y0 = static_cast<uint32_t>(std::clamp(static_cast<int>(std::floor(src_y)), 0, static_cast<int>(height - 1)));
        const uint32_t y1 = std::min(y0 + 1u, height - 1u);
        const float fy = std::clamp(src_y - static_cast<float>(y0), 0.0f, 1.0f);

        for (uint32_t x = 0; x < new_w; ++x) {
            const float src_x = (static_cast<float>(x) + 0.5f) * static_cast<float>(width) / static_cast<float>(new_w) - 0.5f;
            const uint32_t x0 = static_cast<uint32_t>(std::clamp(static_cast<int>(std::floor(src_x)), 0, static_cast<int>(width - 1)));
            const uint32_t x1 = std::min(x0 + 1u, width - 1u);
            const float fx = std::clamp(src_x - static_cast<float>(x0), 0.0f, 1.0f);

            const uint8_t* p00 = pixels.data() + (static_cast<size_t>(y0) * width + x0) * 4u;
            const uint8_t* p10 = pixels.data() + (static_cast<size_t>(y0) * width + x1) * 4u;
            const uint8_t* p01 = pixels.data() + (static_cast<size_t>(y1) * width + x0) * 4u;
            const uint8_t* p11 = pixels.data() + (static_cast<size_t>(y1) * width + x1) * 4u;

            uint8_t* out = dst.data() + (static_cast<size_t>(y) * new_w + x) * 4u;
            for (int c = 0; c < 4; ++c) {
                const float top = static_cast<float>(p00[c]) * (1.0f - fx) + static_cast<float>(p10[c]) * fx;
                const float bot = static_cast<float>(p01[c]) * (1.0f - fx) + static_cast<float>(p11[c]) * fx;
                const float val = top * (1.0f - fy) + bot * fy;
                out[c] = static_cast<uint8_t>(std::clamp(std::lround(val), 0l, 255l));
            }
        }
    }

    pixels = std::move(dst);
    width = new_w;
    height = new_h;
}

} // namespace

ConvertResult convert_mod_dir_to_xxmivk(
    const std::string& input_dir,
    const std::string& output_bundle_path,
    const std::string& target_game,
    bool low_ram_preset,
    uint32_t max_tex_dim)
{
    if (low_ram_preset && max_tex_dim == 0) {
        max_tex_dim = 1024u;
    }
    ConvertResult res;
    std::error_code ec;
    const fs::path in_root(input_dir);
    if (!fs::exists(in_root, ec) || !fs::is_directory(in_root, ec)) {
        res.error_message = "Input mod directory does not exist: " + input_dir;
        return res;
    }

    std::vector<fs::path> ini_files;
    for (fs::recursive_directory_iterator it(in_root, fs::directory_options::skip_permission_denied, ec), end;
         it != end; it.increment(ec)) {
        if (ec) continue;
        const fs::path p = it->path();
        if (!it->is_regular_file(ec)) continue;
        if (to_lower(p.extension().string()) != ".ini") continue;
        if (is_disabled_path(in_root, p)) continue;
        ini_files.push_back(p);
    }

    if (ini_files.empty()) {
        res.error_message = "No active .ini files found in mod directory";
        return res;
    }
    std::sort(ini_files.begin(), ini_files.end());

    std::vector<IniSection> sections;
    for (const auto& ini : ini_files) {
        auto parsed = parse_ini_file(ini);
        sections.insert(sections.end(),
                        std::make_move_iterator(parsed.begin()),
                        std::make_move_iterator(parsed.end()));
    }

    StringTableBuilder strtab;
    std::unordered_map<std::string, uint16_t> var_ids;
    std::vector<VarEntry> var_entries;

    auto ensure_var = [&](const std::string& raw_name, float init_val) -> uint16_t {
        std::string vn = to_lower(trim(raw_name));
        auto it = var_ids.find(vn);
        if (it != var_ids.end()) return it->second;
        const uint16_t vid = static_cast<uint16_t>(var_entries.size());
        var_ids[vn] = vid;
        VarEntry ve{};
        ve.var_id = vid;
        ve.flags = 0x01;
        ve.name_offset = strtab.add(vn);
        ve.init_value = init_val;
        ve.min_value = 0.0f;
        ve.max_value = 1.0f;
        ve.step_value = 1.0f;
        var_entries.push_back(ve);
        return vid;
    };

    // 1. Parse [Constants] and [Key*]
    for (const auto& sec : sections) {
        const std::string sec_low = to_lower(sec.name);
        if (sec_low == "constants") {
            for (const auto& line : sec.lines) {
                std::string l = line;
                if (starts_with_ci(l, "global ")) l = trim(l.substr(7));
                if (starts_with_ci(l, "persist ")) l = trim(l.substr(8));
                const size_t eq = l.find('=');
                if (eq == std::string::npos) continue;
                const std::string lhs = trim(l.substr(0, eq));
                const std::string rhs = trim(l.substr(eq + 1));
                float v = 0.0f;
                if (!lhs.empty() && lhs[0] == '$' && parse_float_strict(rhs, v)) {
                    ensure_var(lhs, v);
                }
            }
        } else if (starts_with_ci(sec.name, "key")) {
            for (const auto& line : sec.lines) {
                const size_t eq = line.find('=');
                if (eq == std::string::npos) continue;
                const std::string lhs = trim(line.substr(0, eq));
                if (lhs.empty() || lhs[0] != '$') continue;
                const std::string rhs = trim(line.substr(eq + 1));
                std::vector<float> vals;
                std::stringstream ss(rhs);
                std::string tok;
                while (std::getline(ss, tok, ',')) {
                    float fv = 0.0f;
                    if (parse_float_strict(tok, fv)) vals.push_back(fv);
                }
                if (!vals.empty()) {
                    const uint16_t vid = ensure_var(lhs, vals.front());
                    auto [min_it, max_it] = std::minmax_element(vals.begin(), vals.end());
                    float min_v = *min_it;
                    float max_v = *max_it;
                    float step_v = 1.0f;
                    if (vals.size() >= 2) {
                        std::vector<float> sorted = vals;
                        std::sort(sorted.begin(), sorted.end());
                        float best_diff = 0.0f;
                        for (size_t i = 1; i < sorted.size(); ++i) {
                            const float d = sorted[i] - sorted[i - 1];
                            if (d > 1e-5f && (best_diff == 0.0f || d < best_diff)) {
                                best_diff = d;
                            }
                        }
                        if (best_diff > 0.0f) step_v = best_diff;
                    }
                    var_entries[vid].min_value = min_v;
                    var_entries[vid].max_value = max_v;
                    var_entries[vid].step_value = step_v;
                }
            }
        }
    }

    // 2. Parse [Resource*]
    std::unordered_map<std::string, uint32_t> assets_by_name;
    std::vector<AssetRecord> asset_records;

    for (const auto& sec : sections) {
        if (!starts_with_ci(sec.name, "resource")) continue;
        std::unordered_map<std::string, std::string> kv;
        for (const auto& line : sec.lines) {
            const size_t eq = line.find('=');
            if (eq == std::string::npos) continue;
            kv[to_lower(trim(line.substr(0, eq)))] = trim(line.substr(eq + 1));
        }
        auto fn_it = kv.find("filename");
        if (fn_it == kv.end() || fn_it->second.empty()) continue;

        const std::string rel = normalize_rel_path(fn_it->second);
        const fs::path fpath = sec.ini_dir / rel;
        if (!fs::is_regular_file(fpath, ec)) {
            res.warnings.push_back("Missing asset file for [" + sec.name + "]: " + fn_it->second);
            continue;
        }

        std::vector<uint8_t> raw;
        if (!read_file_bytes(fpath, raw)) {
            res.warnings.push_back("Failed to read asset file for [" + sec.name + "]: " + fn_it->second);
            continue;
        }

        const uint32_t aid = static_cast<uint32_t>(asset_records.size() + 1);
        const std::string ext = to_lower(fpath.extension().string());
        const std::string res_type = kv.count("type") ? to_lower(kv["type"]) : "";

        AssetRecord rec{};
        rec.asset_id = aid;
        rec.mip_levels = 1;
        rec.name_offset = strtab.add(sec.name);

        if (res_type == "buffer" || ext == ".buf" || ext == ".ib" || ext == ".vb") {
            const bool is_ib = (ext == ".ib") || (kv.count("format") > 0 && ext != ".vb");
            if (is_ib) {
                const std::string fmt_s = kv.count("format") ? kv["format"] : "32";
                const uint32_t elem = (fmt_s.find("16") != std::string::npos) ? 2u : 4u;
                rec.type = AssetType::IndexBuffer;
                rec.vk_format = (elem == 4u) ? 1u : 0u;
                rec.width_or_stride = elem;
                rec.height_or_count = static_cast<uint32_t>(raw.size() / elem);
                rec.raw = std::move(raw);
            } else {
                int32_t stride = 0;
                if (kv.count("stride")) parse_int_strict(kv["stride"], stride);
                const uint32_t ustride = stride > 0 ? static_cast<uint32_t>(stride) : 0u;
                rec.type = AssetType::VertexBuffer;
                rec.vk_format = 0;
                rec.width_or_stride = ustride;
                rec.height_or_count = (ustride > 0u) ? static_cast<uint32_t>(raw.size() / ustride) : 0u;
                rec.raw = std::move(raw);
            }
        } else if (ext == ".dds") {
            rec.type = AssetType::TextureDds;
            DecodedDds dec = decode_dds_bytes(raw, sec.name + " (" + fn_it->second + ")");
            if (dec.decoded) {
                std::vector<uint8_t>().swap(raw);
                if (max_tex_dim > 0 && (dec.vk_format == 37u || dec.vk_format == 43u)) {
                    downscale_rgba8_if_needed(dec.pixels, dec.width, dec.height, max_tex_dim);
                }
                rec.vk_format = dec.vk_format;
                rec.width_or_stride = dec.width;
                rec.height_or_count = dec.height;
                rec.raw = std::move(dec.pixels);
                res.textures_decoded++;
            } else {
                if (!dec.warning.empty()) res.warnings.push_back(dec.warning);
                rec.vk_format = 0;
                rec.raw = std::move(raw);
            }
        } else {
            rec.type = AssetType::TextureImg;
            rec.vk_format = 0;
            rec.raw = std::move(raw);
        }

        assets_by_name[to_lower(sec.name)] = aid;
        asset_records.push_back(std::move(rec));
    }

    // 3. Parse [TextureOverride*] and [ShaderOverride*]
    std::vector<Instruction> bytecode;
    std::vector<RuleRecord> rule_records;

    for (const auto& sec : sections) {
        const bool is_tex_ov = starts_with_ci(sec.name, "textureoverride");
        const bool is_sh_ov = starts_with_ci(sec.name, "shaderoverride");
        if (!is_tex_ov && !is_sh_ov) continue;

        uint64_t pc_hash = 0;
        int32_t m_first = -1, m_count = -1, m_vcount = -1;
        int32_t ov_vcount = -1, ov_stride = -1;
        MatchTarget target = is_sh_ov ? MatchTarget::Shader : MatchTarget::VertexBuffer;
        const uint32_t start_idx = static_cast<uint32_t>(bytecode.size());
        int32_t pending_false_jmp = -1;
        std::vector<uint32_t> end_jmps;

        for (const auto& line : sec.lines) {
            const std::string low = to_lower(line);
            const size_t eq = line.find('=');

            if (starts_with_ci(low, "hash") && eq != std::string::npos) {
                parse_hex_u64(line.substr(eq + 1), pc_hash);
            } else if (starts_with_ci(low, "match_first_index") && eq != std::string::npos) {
                parse_int_strict(line.substr(eq + 1), m_first);
                if (!is_sh_ov) target = MatchTarget::IndexBuffer;
            } else if (starts_with_ci(low, "match_index_count") && eq != std::string::npos) {
                parse_int_strict(line.substr(eq + 1), m_count);
                if (!is_sh_ov) target = MatchTarget::IndexBuffer;
            } else if (starts_with_ci(low, "match_vertex_count") && eq != std::string::npos) {
                parse_int_strict(line.substr(eq + 1), m_vcount);
            } else if (starts_with_ci(low, "override_vertex_count") && eq != std::string::npos) {
                parse_int_strict(line.substr(eq + 1), ov_vcount);
                target = MatchTarget::VertexLimitRaise;
            } else if (starts_with_ci(low, "override_byte_stride") && eq != std::string::npos) {
                parse_int_strict(line.substr(eq + 1), ov_stride);
            } else if (starts_with_ci(low, "handling") && low.find("skip") != std::string::npos) {
                bytecode.push_back(Instruction{OpCode::SKIP_DRAW, 0, 0, 0});
            } else if (!low.empty() && low[0] == '$' && eq != std::string::npos) {
                const std::string vn = trim(line.substr(0, eq));
                float vv = 0.0f;
                if (parse_float_strict(line.substr(eq + 1), vv)) {
                    const uint16_t vid = ensure_var(vn, vv);
                    bytecode.push_back(Instruction{OpCode::SET_VAR, 0, vid, float_bits(vv)});
                }
            } else if (starts_with_ci(low, "if ") || starts_with_ci(low, "elif ")) {
                if (starts_with_ci(low, "elif ")) {
                    end_jmps.push_back(static_cast<uint32_t>(bytecode.size()));
                    bytecode.push_back(Instruction{OpCode::JMP, 0, 0, 0});
                    if (pending_false_jmp >= 0) {
                        bytecode[static_cast<size_t>(pending_false_jmp)].arg1 =
                            static_cast<uint32_t>(bytecode.size()) - static_cast<uint32_t>(pending_false_jmp);
                        pending_false_jmp = -1;
                    }
                }
                const std::string cond = trim(line.substr(starts_with_ci(low, "elif ") ? 5 : 3));
                const std::string cond_low = to_lower(cond);
                if (cond_low.find("draw_type") != std::string::npos) {
                    uint16_t mask = 0;
                    if (cond_low.find("draw_type == 1") != std::string::npos) mask |= 1;
                    if (cond_low.find("draw_type == 2") != std::string::npos) mask |= 2;
                    if (cond_low.find("draw_type == 4") != std::string::npos) mask |= 4;
                    bytecode.push_back(Instruction{OpCode::CMP_DRAW_TYPE, 0, mask, 0});
                } else {
                    const size_t eqeq = cond.find("==");
                    if (eqeq != std::string::npos) {
                        const std::string vn = trim(cond.substr(0, eqeq));
                        float cmp_val = 0.0f;
                        if (!vn.empty() && vn[0] == '$' && parse_float_strict(cond.substr(eqeq + 2), cmp_val)) {
                            const uint16_t vid = ensure_var(vn, 0.0f);
                            bytecode.push_back(Instruction{OpCode::CMP_VAR_EQ, 0, vid, float_bits(cmp_val)});
                        }
                    }
                }
                pending_false_jmp = static_cast<int32_t>(bytecode.size());
                bytecode.push_back(Instruction{OpCode::JMP_IF_FALSE, 0, 0, 0});
            } else if (low == "endif") {
                if (pending_false_jmp >= 0) {
                    bytecode[static_cast<size_t>(pending_false_jmp)].arg1 =
                        static_cast<uint32_t>(bytecode.size()) - static_cast<uint32_t>(pending_false_jmp);
                    pending_false_jmp = -1;
                }
                for (uint32_t j : end_jmps) {
                    bytecode[j].arg1 = static_cast<uint32_t>(bytecode.size()) - j;
                }
                end_jmps.clear();
            } else if (starts_with_ci(low, "vb") && eq != std::string::npos) {
                int32_t slot = -1;
                if (parse_int_strict(low.substr(2, eq - 2), slot) && slot >= 0) {
                    const std::string ref_name = trim(line.substr(eq + 1));
                    auto it = assets_by_name.find(to_lower(ref_name));
                    if (it != assets_by_name.end()) {
                        bytecode.push_back(Instruction{OpCode::BIND_VB, 0, static_cast<uint16_t>(slot), it->second});
                    } else {
                        res.warnings.push_back("Unresolved VB in [" + sec.name + "]: " + ref_name);
                    }
                }
            } else if (starts_with_ci(low, "ib") && eq != std::string::npos && trim(low.substr(0, eq)) == "ib") {
                if (!is_sh_ov) target = MatchTarget::IndexBuffer;
                const std::string ref_name = trim(line.substr(eq + 1));
                auto it = assets_by_name.find(to_lower(ref_name));
                if (it != assets_by_name.end()) {
                    bytecode.push_back(Instruction{OpCode::BIND_IB, 0, 1, it->second});
                } else {
                    res.warnings.push_back("Unresolved IB in [" + sec.name + "]: " + ref_name);
                }
            } else if (starts_with_ci(low, "checktextureoverride")) {
                bytecode.push_back(Instruction{OpCode::CHECK_IB_OV, 0, 0, 0});
            } else if (starts_with_ci(low, "resource\\zzmi\\") && eq != std::string::npos) {
                const std::string lhs = trim(low.substr(0, eq));
                std::string rhs = trim(line.substr(eq + 1));
                if (starts_with_ci(rhs, "ref ")) rhs = trim(rhs.substr(4));
                const size_t slash = lhs.find_last_of('\\');
                const std::string slot_name = (slash == std::string::npos) ? lhs : lhs.substr(slash + 1);
                uint16_t sem_id = 0;
                bool valid_sem = true;
                if (slot_name == "diffuse") sem_id = 0;
                else if (slot_name == "normalmap") sem_id = 1;
                else if (slot_name == "lightmap") sem_id = 2;
                else if (slot_name == "materialmap") sem_id = 3;
                else valid_sem = false;

                if (valid_sem) {
                    auto it = assets_by_name.find(to_lower(rhs));
                    if (it != assets_by_name.end()) {
                        bytecode.push_back(Instruction{OpCode::STAGE_SEM_TEX, 0, sem_id, it->second});
                    } else {
                        res.warnings.push_back("Unresolved semantic texture in [" + sec.name + "]: " + rhs);
                    }
                }
            } else if (starts_with_ci(low, "ps-t") && eq != std::string::npos) {
                int32_t slot = -1;
                if (parse_int_strict(low.substr(4, eq - 4), slot) && slot >= 0) {
                    const std::string ref_name = trim(line.substr(eq + 1));
                    auto it = assets_by_name.find(to_lower(ref_name));
                    if (it != assets_by_name.end()) {
                        bytecode.push_back(Instruction{OpCode::BIND_RAW_TEX, 0, static_cast<uint16_t>(slot), it->second});
                    } else {
                        res.warnings.push_back("Unresolved ps-t in [" + sec.name + "]: " + ref_name);
                    }
                }
            } else if (starts_with_ci(low, "run") && low.find("settextures") != std::string::npos) {
                bytecode.push_back(Instruction{OpCode::APPLY_SEM_TEX, 0, 0, 0});
            } else if (starts_with_ci(low, "drawindexed") && eq != std::string::npos) {
                std::stringstream ss(line.substr(eq + 1));
                std::string p0, p1;
                if (std::getline(ss, p0, ',') && std::getline(ss, p1, ',')) {
                    int32_t cnt = 0, start = 0;
                    if (parse_int_strict(p0, cnt) && parse_int_strict(p1, start)) {
                        bytecode.push_back(Instruction{
                            OpCode::DRAW_INDEXED, 0,
                            static_cast<uint16_t>(start), static_cast<uint32_t>(cnt)
                        });
                    }
                }
            } else if (starts_with_ci(low, "draw") && eq != std::string::npos && trim(low.substr(0, eq)) == "draw") {
                std::stringstream ss(line.substr(eq + 1));
                std::string p0, p1;
                if (std::getline(ss, p0, ',') && std::getline(ss, p1, ',')) {
                    int32_t cnt = 0, start = 0;
                    if (parse_int_strict(p0, cnt) && parse_int_strict(p1, start)) {
                        bytecode.push_back(Instruction{
                            OpCode::DRAW_OR_DISPATCH, 0,
                            static_cast<uint16_t>(start), static_cast<uint32_t>(cnt)
                        });
                    }
                }
            }
        }

        if (pending_false_jmp >= 0) {
            bytecode[static_cast<size_t>(pending_false_jmp)].arg1 =
                static_cast<uint32_t>(bytecode.size()) - static_cast<uint32_t>(pending_false_jmp);
        }
        for (uint32_t j : end_jmps) {
            bytecode[j].arg1 = static_cast<uint32_t>(bytecode.size()) - j;
        }

        if (ov_vcount > 0) {
            bytecode.push_back(Instruction{
                OpCode::RESIZE_BUFFER, 0,
                static_cast<uint16_t>(std::max(ov_stride, 0)),
                static_cast<uint32_t>(ov_vcount)
            });
        }

        RuleRecord r{};
        r.match_hash = pc_hash;
        r.target = target;
        r.priority = 0;
        r.match_first_index = m_first;
        r.match_index_count = m_count;
        r.match_vertex_count = m_vcount;
        r.bytecode_start = start_idx;
        r.bytecode_len = static_cast<uint32_t>(bytecode.size()) - start_idx;
        rule_records.push_back(r);
    }

    std::sort(rule_records.begin(), rule_records.end(), [](const RuleRecord& a, const RuleRecord& b) {
        if (a.match_hash != b.match_hash) return a.match_hash < b.match_hash;
        if (a.match_first_index != b.match_first_index) return a.match_first_index < b.match_first_index;
        return a.match_index_count < b.match_index_count;
    });

    // 4. Pack binary matching xxmivk_format.hpp
    const uint32_t asset_table_off = 64u;
    const uint32_t var_table_off = asset_table_off + static_cast<uint32_t>(asset_records.size()) * 48u;
    const uint32_t rule_table_off = var_table_off + static_cast<uint32_t>(var_entries.size()) * 24u;
    const uint32_t bytecode_off = rule_table_off + static_cast<uint32_t>(rule_records.size()) * 40u;
    const uint32_t strtab_off = bytecode_off + static_cast<uint32_t>(bytecode.size()) * 8u;
    const uint32_t payload_off = align16(strtab_off + static_cast<uint32_t>(strtab.bytes().size()));

    std::vector<uint8_t> payload_blob;
    for (auto& rec : asset_records) {
        const uint32_t cur_pos = payload_off + static_cast<uint32_t>(payload_blob.size());
        const uint32_t pad = align16(cur_pos) - cur_pos;
        if (pad > 0) payload_blob.insert(payload_blob.end(), pad, 0);
        rec.data_offset = payload_off + static_cast<uint32_t>(payload_blob.size());
        rec.data_size = static_cast<uint32_t>(rec.raw.size());
        payload_blob.insert(payload_blob.end(), rec.raw.begin(), rec.raw.end());
    }

    std::vector<uint8_t> body;
    body.reserve((payload_off - 64u) + payload_blob.size());

    auto append_bytes = [&](const void* ptr, size_t sz) {
        const auto* p = static_cast<const uint8_t*>(ptr);
        body.insert(body.end(), p, p + sz);
    };

    for (const auto& rec : asset_records) {
        AssetEntry ae{};
        ae.asset_id = rec.asset_id;
        ae.type = rec.type;
        ae.mip_levels = rec.mip_levels;
        ae.vk_binding_hint = rec.vk_binding_hint;
        ae.vk_format = rec.vk_format;
        ae.width_or_stride = rec.width_or_stride;
        ae.height_or_count = rec.height_or_count;
        ae.data_offset = rec.data_offset;
        ae.data_size = rec.data_size;
        ae.name_offset = rec.name_offset;
        append_bytes(&ae, sizeof(ae));
    }
    for (const auto& ve : var_entries) {
        append_bytes(&ve, sizeof(ve));
    }
    for (const auto& rr : rule_records) {
        RuleEntry re{};
        re.match_hash = rr.match_hash;
        re.target = rr.target;
        re.priority = rr.priority;
        re.match_first_index = rr.match_first_index;
        re.match_index_count = rr.match_index_count;
        re.match_vertex_count = rr.match_vertex_count;
        re.bytecode_start = rr.bytecode_start;
        re.bytecode_len = rr.bytecode_len;
        append_bytes(&re, sizeof(re));
    }
    for (const auto& inst : bytecode) {
        append_bytes(&inst, sizeof(inst));
    }
    append_bytes(strtab.bytes().data(), strtab.bytes().size());
    if (body.size() + 64u < payload_off) {
        body.insert(body.end(), payload_off - (body.size() + 64u), 0);
    }
    body.insert(body.end(), payload_blob.begin(), payload_blob.end());

    XxmiVkHeader hdr{};
    hdr.magic = XXMIVK_MAGIC;
    hdr.version = XXMIVK_VERSION;
    hdr.flags = 0x02;
    hdr.game_id_hash = XxmiRuntime::blake2b_64(
        reinterpret_cast<const uint8_t*>(target_game.data()), target_game.size());
    hdr.payload_checksum = XxmiRuntime::blake2b_64(body.data(), body.size());
    hdr.asset_count = static_cast<uint32_t>(asset_records.size());
    hdr.var_count = static_cast<uint32_t>(var_entries.size());
    hdr.rule_count = static_cast<uint32_t>(rule_records.size());
    hdr.inst_count = static_cast<uint32_t>(bytecode.size());
    hdr.asset_table_offset = asset_table_off;
    hdr.var_table_offset = var_table_off;
    hdr.rule_table_offset = rule_table_off;
    hdr.bytecode_offset = bytecode_off;
    hdr.string_table_offset = strtab_off;
    hdr.payload_offset = payload_off;

    const fs::path out_path(output_bundle_path);
    if (out_path.has_parent_path()) {
        fs::create_directories(out_path.parent_path(), ec);
    }
    const fs::path tmp_path(output_bundle_path + ".tmp");
    {
        std::ofstream ofs(tmp_path, std::ios::binary | std::ios::trunc);
        if (!ofs.is_open()) {
            res.error_message = "Failed to open output bundle for writing: " + output_bundle_path;
            return res;
        }
        ofs.write(reinterpret_cast<const char*>(&hdr), sizeof(hdr));
        if (!body.empty()) {
            ofs.write(reinterpret_cast<const char*>(body.data()), static_cast<std::streamsize>(body.size()));
        }
        ofs.flush();
        if (!ofs.good()) {
            res.error_message = "Failed while writing output bundle: " + output_bundle_path;
            return res;
        }
    }
    fs::rename(tmp_path, out_path, ec);
    if (ec) {
        res.error_message = "Failed to finalize output bundle: " + ec.message();
        return res;
    }

    res.ok = true;
    res.assets = hdr.asset_count;
    res.rules = hdr.rule_count;
    res.vars = hdr.var_count;
    return res;
}
