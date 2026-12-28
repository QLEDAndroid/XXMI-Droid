#include "xxmi_blk.hpp"

#include <algorithm>
#include <array>
#include <cstring>
#include <sstream>
#include <unordered_set>

// Declared in native/third_party/ooz/kraken.cpp
extern int Kraken_Decompress(const unsigned char* src, size_t src_len, unsigned char* dst, size_t dst_len);

namespace xxmi::blk {

namespace {

constexpr uint64_t kPrime64_1 = 0x9E3779B185EBCA87ULL;
constexpr uint64_t kPrime64_2 = 0xC2B2AE3D27D4EB4FULL;
constexpr uint64_t kPrime64_3 = 0x165667B19E3779F9ULL;
constexpr uint64_t kPrime64_4 = 0x85EBCA77C2B2AE63ULL;
constexpr uint64_t kPrime64_5 = 0x27D4EB2F165667C5ULL;

inline uint64_t rotl64(uint64_t x, int r) {
    return (x << r) | (x >> (64 - r));
}

inline uint32_t readU32LE(const uint8_t* p) {
    uint32_t v;
    std::memcpy(&v, p, sizeof(v));
    return v;
}

inline uint64_t readU64LE(const uint8_t* p) {
    uint64_t v;
    std::memcpy(&v, p, sizeof(v));
    return v;
}

inline void writeU32LE(uint8_t* p, uint32_t v) {
    std::memcpy(p, &v, sizeof(v));
}

inline uint64_t xxh64Round(uint64_t acc, uint64_t input) {
    acc += input * kPrime64_2;
    acc = rotl64(acc, 31);
    acc *= kPrime64_1;
    return acc;
}

inline uint64_t xxh64MergeRound(uint64_t acc, uint64_t val) {
    val = xxh64Round(0, val);
    acc ^= val;
    acc = acc * kPrime64_1 + kPrime64_4;
    return acc;
}

struct GfTables {
    uint8_t exp[256]{};
    uint8_t log[256]{};
    constexpr GfTables() {
        uint32_t x = 1;
        for (int i = 0; i < 255; ++i) {
            exp[i] = static_cast<uint8_t>(x);
            log[x] = static_cast<uint8_t>(i);
            const uint32_t x2 = (x << 1) ^ ((x & 0x80U) ? 0x11BU : 0U);
            x = (x2 ^ x) & 0xFFU;
        }
        exp[255] = exp[0];
    }
};

constexpr GfTables kGfTables{};

inline uint8_t gfMul(uint8_t a, uint8_t b) {
    if (a == 0 || b == 0) return 0;
    return kGfTables.exp[(static_cast<int>(kGfTables.log[a]) + static_cast<int>(kGfTables.log[b])) % 255];
}

inline uint8_t gfInv(uint8_t a) {
    if (a == 0) return 0;
    const int l = kGfTables.log[a];
    return kGfTables.exp[(255 - l) % 255];
}

bool buildInvSbox4(const uint8_t sbox[1024], uint8_t inv_sbox[1024]) {
    for (int k = 0; k < 4; ++k) {
        std::array<bool, 256> seen{};
        const uint8_t* src = sbox + k * 256;
        uint8_t* dst = inv_sbox + k * 256;
        for (int i = 0; i < 256; ++i) {
            const uint8_t v = src[i];
            if (seen[v]) return false;
            seen[v] = true;
            dst[v] = static_cast<uint8_t>(i);
        }
    }
    return true;
}

bool validateShiftRow3(const uint8_t shift_row[48]) {
    for (int r = 0; r < 3; ++r) {
        std::array<bool, 16> seen{};
        const uint8_t* sr = shift_row + r * 16;
        for (int i = 0; i < 16; ++i) {
            const uint8_t v = sr[i];
            if (v >= 16 || seen[v]) return false;
            seen[v] = true;
        }
    }
    return true;
}

void mhy1EncryptChunk(
    uint8_t block[16],
    const Mhy1Keys& keys,
    const uint8_t inv_sbox[1024],
    const uint8_t inv_mul[8]) {
    for (int row = 0; row < 3; ++row) {
        const uint8_t* sr = keys.shift_row + row * 16;
        uint8_t tmp[16];
        for (int j = 0; j < 16; ++j) {
            const uint8_t u = gfMul(block[j] ^ keys.key[j & 7], inv_mul[j & 7]);
            const uint8_t x = inv_sbox[(j & 3) * 256 + u];
            tmp[sr[j]] = x;
        }
        std::memcpy(block, tmp, 16);
    }
}

void mhy1DecryptChunk(uint8_t block[16], const Mhy1Keys& keys) {
    for (int row = 2; row >= 0; --row) {
        const uint8_t* sr = keys.shift_row + row * 16;
        uint8_t tmp[16];
        for (int j = 0; j < 16; ++j) {
            const uint8_t x = block[sr[j]];
            const uint8_t s = keys.sbox[(j & 3) * 256 + x];
            const uint8_t m = keys.mul[j & 7] ? keys.mul[j & 7] : 1;
            tmp[j] = gfMul(s, m) ^ keys.key[j & 7];
        }
        std::memcpy(block, tmp, 16);
    }
}

} // namespace

uint64_t xxh64(const uint8_t* data, size_t len, uint64_t seed) {
    const uint8_t* p = data;
    const uint8_t* end = data + len;
    uint64_t h64 = 0;

    if (len >= 32) {
        const uint8_t* const limit = end - 32;
        uint64_t v1 = seed + kPrime64_1 + kPrime64_2;
        uint64_t v2 = seed + kPrime64_2;
        uint64_t v3 = seed + 0;
        uint64_t v4 = seed - kPrime64_1;

        do {
            v1 = xxh64Round(v1, readU64LE(p)); p += 8;
            v2 = xxh64Round(v2, readU64LE(p)); p += 8;
            v3 = xxh64Round(v3, readU64LE(p)); p += 8;
            v4 = xxh64Round(v4, readU64LE(p)); p += 8;
        } while (p <= limit);

        h64 = rotl64(v1, 1) + rotl64(v2, 7) + rotl64(v3, 12) + rotl64(v4, 18);
        h64 = xxh64MergeRound(h64, v1);
        h64 = xxh64MergeRound(h64, v2);
        h64 = xxh64MergeRound(h64, v3);
        h64 = xxh64MergeRound(h64, v4);
    } else {
        h64 = seed + kPrime64_5;
    }

    h64 += static_cast<uint64_t>(len);

    while (p + 8 <= end) {
        uint64_t k1 = xxh64Round(0, readU64LE(p));
        h64 ^= k1;
        h64 = rotl64(h64, 27) * kPrime64_1 + kPrime64_4;
        p += 8;
    }

    if (p + 4 <= end) {
        h64 ^= static_cast<uint64_t>(readU32LE(p)) * kPrime64_1;
        h64 = rotl64(h64, 23) * kPrime64_2 + kPrime64_3;
        p += 4;
    }

    while (p < end) {
        h64 ^= static_cast<uint64_t>(*p) * kPrime64_5;
        h64 = rotl64(h64, 11) * kPrime64_1;
        ++p;
    }

    h64 ^= h64 >> 33;
    h64 *= kPrime64_2;
    h64 ^= h64 >> 29;
    h64 *= kPrime64_3;
    h64 ^= h64 >> 32;
    return h64;
}

bool mhy1ParseHeader(const uint8_t* frame, size_t frame_len, Mhy1HeaderInfo& out) {
    out = {};
    if (!frame || frame_len < 16) return false;
    if (frame[0] != 'm' || frame[1] != 'h' || frame[2] != 'y' || frame[3] != '1') {
        return false;
    }
    out.valid_magic = true;
    out.payload_size = readU32LE(frame + 4);
    out.flags = readU32LE(frame + 8);
    out.seed = readU32LE(frame + 12);
    return true;
}

bool mhy1EncryptFrame(
    const uint8_t* plain,
    size_t plain_len,
    const Mhy1Keys& keys,
    uint32_t seed,
    std::vector<uint8_t>& out_frame) {
    if (!plain && plain_len > 0) return false;
    uint8_t inv_sbox[1024];
    if (!buildInvSbox4(keys.sbox, inv_sbox) || !validateShiftRow3(keys.shift_row)) {
        return false;
    }
    uint8_t inv_mul[8];
    for (int i = 0; i < 8; ++i) {
        const uint8_t m = keys.mul[i] ? keys.mul[i] : 1;
        inv_mul[i] = gfInv(m);
    }

    const size_t padded_len = ((plain_len + 15) / 16) * 16;
    out_frame.assign(16 + padded_len, 0);
    out_frame[0] = 'm';
    out_frame[1] = 'h';
    out_frame[2] = 'y';
    out_frame[3] = '1';
    writeU32LE(out_frame.data() + 4, static_cast<uint32_t>(plain_len));
    writeU32LE(out_frame.data() + 8, 1U); // encrypted frame flag
    writeU32LE(out_frame.data() + 12, seed);

    for (size_t i = 0; i < plain_len; ++i) {
        out_frame[16 + i] = plain[i] ^ keys.stream_key[(i + seed) & 0xFF];
    }

    const uint32_t num_blocks = static_cast<uint32_t>(padded_len / 16);
    for (uint32_t b = 0; b < num_blocks; ++b) {
        mhy1EncryptChunk(out_frame.data() + 16 + static_cast<size_t>(b) * 16, keys, inv_sbox, inv_mul);
    }
    return true;
}

bool mhy1DecryptFrame(
    const uint8_t* frame,
    size_t frame_len,
    const Mhy1Keys& keys,
    std::vector<uint8_t>& out_plain) {
    Mhy1HeaderInfo hdr;
    if (!mhy1ParseHeader(frame, frame_len, hdr)) {
        return false;
    }

    uint8_t inv_sbox[1024];
    if (!buildInvSbox4(keys.sbox, inv_sbox) || !validateShiftRow3(keys.shift_row)) {
        return false;
    }

    // Check for live ZZZ mhy1 ("mhynewec") format at bytes [12..28]
    if (frame_len >= 28) {
        uint8_t hdr_chunk[16];
        std::memcpy(hdr_chunk, frame + 12, 16);
        mhy1DecryptChunk(hdr_chunk, keys);
        if (std::memcmp(hdr_chunk, "mhynewec", 8) == 0) {
            const size_t body_len = frame_len - 12;
            out_plain.resize(body_len);
            std::memcpy(out_plain.data(), hdr_chunk, 16);
            if (body_len > 16) {
                std::memcpy(out_plain.data() + 16, frame + 28, body_len - 16);
                for (size_t i = 16; i + 16 <= body_len; i += 16) {
                    mhy1DecryptChunk(out_plain.data() + i, keys);
                }
                for (size_t i = 16; i < body_len; ++i) {
                    out_plain[i] ^= keys.stream_key[(i - 16) & 0xFF];
                }
            }
            return true;
        }
    }

    const size_t padded_len = ((static_cast<size_t>(hdr.payload_size) + 15) / 16) * 16;
    if (frame_len < 16 + padded_len) {
        return false;
    }

    std::vector<uint8_t> work(padded_len);
    if (padded_len > 0) {
        std::memcpy(work.data(), frame + 16, padded_len);
    }

    const uint32_t num_blocks = static_cast<uint32_t>(padded_len / 16);
    for (uint32_t b = 0; b < num_blocks; ++b) {
        mhy1DecryptChunk(work.data() + static_cast<size_t>(b) * 16, keys);
    }

    out_plain.resize(hdr.payload_size);
    for (size_t i = 0; i < hdr.payload_size; ++i) {
        out_plain[i] = work[i] ^ keys.stream_key[(i + hdr.seed) & 0xFF];
    }
    return true;
}

bool oodleDecode(
    const uint8_t* compressed,
    size_t compressed_len,
    size_t uncompressed_size,
    std::vector<uint8_t>& out_plain) {
    if (uncompressed_size == 0) {
        out_plain.clear();
        return compressed_len == 0;
    }
    if (!compressed || compressed_len == 0) {
        return false;
    }
    // ooz Kraken_Decompress requires 64 bytes of SAFE_SPACE past dst_len
    std::vector<uint8_t> dst(uncompressed_size + 64, 0);
    const int decoded = Kraken_Decompress(
        compressed,
        compressed_len,
        dst.data(),
        uncompressed_size);
    if (decoded < 0 || static_cast<size_t>(decoded) != uncompressed_size) {
        return false;
    }
    dst.resize(uncompressed_size);
    out_plain = std::move(dst);
    return true;
}

bool oodleWriteLiteralFrames(
    const uint8_t* raw,
    size_t raw_len,
    std::vector<uint8_t>& out_compressed) {
    out_compressed.clear();
    if (raw_len == 0) {
        return true;
    }
    if (!raw) {
        return false;
    }

    const size_t num_chunks = (raw_len + kOodleLiteralMaxChunk - 1) / kOodleLiteralMaxChunk;
    out_compressed.reserve(raw_len + num_chunks * 2);

    size_t offset = 0;
    bool first = true;
    while (offset < raw_len) {
        const size_t chunk = std::min(kOodleLiteralMaxChunk, raw_len - offset);
        // Kraken uncompressed quantum header:
        // byte 0: (restart_decoder<<7) | (uncompressed<<6) | 0x0C -> 0xCC (first) or 0x4C (subsequent)
        // byte 1: decoder_type=6 (Kraken), use_checksums=0 -> 0x06
        out_compressed.push_back(first ? 0xCC : 0x4C);
        out_compressed.push_back(0x06);
        out_compressed.insert(out_compressed.end(), raw + offset, raw + offset + chunk);
        offset += chunk;
        first = false;
    }
    return true;
}

std::string probeBundleIndexJson(const uint8_t* data, size_t len) {
    if (!data || len < 64) {
        return R"({"found":false,"reason":"buffer_too_small"})";
    }

    // Optional anchor search for "NapAssetBundleIndexAsset"
    size_t anchor_pos = std::string::npos;
    const char* marker = "NapAssetBundleIndexAsset";
    const size_t marker_len = std::strlen(marker);
    for (size_t i = 0; i + marker_len <= len; ++i) {
        if (std::memcmp(data + i, marker, marker_len) == 0) {
            anchor_pos = i;
            break;
        }
    }

    static constexpr size_t kStrides[] = {20, 24, 28, 32, 36, 40, 44, 48, 56, 64};

    struct Candidate {
        bool found = false;
        size_t table_offset = 0;
        uint32_t entry_count = 0;
        size_t stride = 0;
        int slot_off = -1;
        int logical_id_off = -1;
        int xxh64_off = -1;
        int offset_off = -1;
        int deps_off = -1;
        int score = 0;
    } best;

    const size_t scan_start = (anchor_pos != std::string::npos && anchor_pos > 128) ? 0 : 0;
    const size_t scan_end = len - 64;

    for (size_t off = scan_start; off <= scan_end; off += 4) {
        const uint32_t count = readU32LE(data + off);
        if (count < 8 || count > 200000) continue;

        const size_t array_start = off + 4;
        for (size_t stride : kStrides) {
            const size_t required = static_cast<size_t>(count) * stride;
            if (array_start + required > len) continue;

            const size_t sample_n = std::min<size_t>(count, 32);
            int slot_off = -1;
            int logical_off = -1;
            int xxh64_off = -1;
            int offset_off = -1;
            int deps_off = -1;
            int score = 0;

            // Probe 4-byte fields for slot & deps
            for (size_t f = 0; f + 4 <= stride; f += 4) {
                uint32_t prev = 0;
                bool monotonic_small = true;
                bool all_small = true;
                for (size_t i = 0; i < sample_n; ++i) {
                    const uint32_t v = readU32LE(data + array_start + i * stride + f);
                    if (v > count + 4096) all_small = false;
                    if (i > 0 && v < prev) monotonic_small = false;
                    prev = v;
                }
                if (slot_off < 0 && monotonic_small && all_small) {
                    slot_off = static_cast<int>(f);
                    score += 30;
                } else if (deps_off < 0 && all_small) {
                    deps_off = static_cast<int>(f);
                    score += 10;
                }
            }

            // Probe 8-byte fields for xxh64, logical_id, offset
            for (size_t f = 0; f + 8 <= stride; f += 4) {
                std::unordered_set<uint64_t> uniq;
                bool nonzero = true;
                bool monotonic = true;
                uint64_t prev = 0;
                uint64_t max_val = 0;
                for (size_t i = 0; i < sample_n; ++i) {
                    const uint64_t v = readU64LE(data + array_start + i * stride + f);
                    if (v == 0) nonzero = false;
                    if (i > 0 && v < prev) monotonic = false;
                    if (v > max_val) max_val = v;
                    uniq.insert(v);
                    prev = v;
                }
                if (xxh64_off < 0 && nonzero && uniq.size() == sample_n && max_val > 0x100000000ULL) {
                    xxh64_off = static_cast<int>(f);
                    score += 35;
                } else if (logical_off < 0 && nonzero && uniq.size() == sample_n &&
                           static_cast<int>(f) != xxh64_off) {
                    logical_off = static_cast<int>(f);
                    score += 20;
                } else if (offset_off < 0 && monotonic && max_val < 0x800000000ULL &&
                           static_cast<int>(f) != xxh64_off && static_cast<int>(f) != logical_off) {
                    offset_off = static_cast<int>(f);
                    score += 20;
                }
            }

            if (anchor_pos != std::string::npos && off > anchor_pos && off - anchor_pos < 4096) {
                score += 25;
            }

            if (score > best.score && xxh64_off >= 0 && slot_off >= 0) {
                best.found = true;
                best.table_offset = off;
                best.entry_count = count;
                best.stride = stride;
                best.slot_off = slot_off;
                best.logical_id_off = logical_off;
                best.xxh64_off = xxh64_off;
                best.offset_off = offset_off;
                best.deps_off = deps_off;
                best.score = score;
            }
        }
    }

    std::ostringstream oss;
    oss << "{"
        << "\"found\":" << (best.found ? "true" : "false")
        << ",\"anchor_offset\":" << (anchor_pos == std::string::npos ? -1 : static_cast<long long>(anchor_pos))
        << ",\"table_offset\":" << best.table_offset
        << ",\"entry_count\":" << best.entry_count
        << ",\"stride\":" << best.stride
        << ",\"score\":" << best.score
        << ",\"field_offsets\":{"
        << "\"slot\":" << best.slot_off
        << ",\"logical_id\":" << best.logical_id_off
        << ",\"xxh64\":" << best.xxh64_off
        << ",\"offset\":" << best.offset_off
        << ",\"deps\":" << best.deps_off
        << "}}";
    return oss.str();
}

} // namespace xxmi::blk
