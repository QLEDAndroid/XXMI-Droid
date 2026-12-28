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

inline uint8_t gfMul(uint8_t a, uint8_t b) {
    uint8_t res = 0;
    uint8_t aa = a;
    uint8_t bb = b;
    for (int i = 0; i < 8; ++i) {
        if (bb & 1) res ^= aa;
        bool hi = (aa & 0x80) != 0;
        aa <<= 1;
        if (hi) aa ^= 0x1B;
        bb >>= 1;
    }
    return res;
}

bool buildInvSbox(const uint8_t sbox[256], uint8_t inv_sbox[256]) {
    std::array<bool, 256> seen{};
    for (int i = 0; i < 256; ++i) {
        uint8_t v = sbox[i];
        if (seen[v]) return false;
        seen[v] = true;
        inv_sbox[v] = static_cast<uint8_t>(i);
    }
    return true;
}

bool buildInvShiftRow(const uint8_t shift_row[16], uint8_t inv_shift_row[16]) {
    std::array<bool, 16> seen{};
    for (int i = 0; i < 16; ++i) {
        uint8_t v = shift_row[i];
        if (v >= 16 || seen[v]) return false;
        seen[v] = true;
        inv_shift_row[v] = static_cast<uint8_t>(i);
    }
    return true;
}

void mhy1EncryptBlock(uint8_t block[16], const Mhy1Keys& keys, uint32_t block_idx, uint32_t seed) {
    uint8_t state[16];
    for (int i = 0; i < 16; ++i) {
        const uint8_t sk = keys.stream_key[i] ^ static_cast<uint8_t>((seed >> ((i & 3) * 8)) ^ (block_idx + i));
        state[i] = block[i] ^ sk ^ keys.key[i];
    }
    uint8_t sub[16];
    for (int i = 0; i < 16; ++i) {
        sub[i] = keys.sbox[state[i]];
    }
    uint8_t permuted[16];
    for (int i = 0; i < 16; ++i) {
        permuted[i] = sub[keys.shift_row[i]];
    }
    for (int i = 0; i < 16; ++i) {
        const uint8_t m = keys.mul[i] ? keys.mul[i] : 1;
        block[i] = gfMul(permuted[i], m) ^ keys.key[(i + 7) & 15];
    }
}

bool mhy1DecryptBlock(
    uint8_t block[16],
    const Mhy1Keys& keys,
    const uint8_t inv_sbox[256],
    const uint8_t inv_shift_row[16],
    const uint8_t inv_mul[16],
    uint32_t block_idx,
    uint32_t seed) {
    uint8_t permuted[16];
    for (int i = 0; i < 16; ++i) {
        uint8_t x = block[i] ^ keys.key[(i + 7) & 15];
        permuted[i] = gfMul(x, inv_mul[i]);
    }
    uint8_t sub[16];
    for (int i = 0; i < 16; ++i) {
        sub[i] = permuted[inv_shift_row[i]];
    }
    for (int i = 0; i < 16; ++i) {
        const uint8_t state = inv_sbox[sub[i]];
        const uint8_t sk = keys.stream_key[i] ^ static_cast<uint8_t>((seed >> ((i & 3) * 8)) ^ (block_idx + i));
        block[i] = state ^ sk ^ keys.key[i];
    }
    return true;
}

uint8_t gfInv(uint8_t a) {
    if (a == 0) return 0;
    // a^254 in GF(2^8)
    uint8_t res = 1;
    uint8_t base = a;
    uint8_t exp = 254;
    while (exp > 0) {
        if (exp & 1) res = gfMul(res, base);
        base = gfMul(base, base);
        exp >>= 1;
    }
    return res;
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
    uint8_t inv_sbox[256];
    uint8_t inv_shift[16];
    if (!buildInvSbox(keys.sbox, inv_sbox) || !buildInvShiftRow(keys.shift_row, inv_shift)) {
        return false;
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

    if (plain_len > 0) {
        std::memcpy(out_frame.data() + 16, plain, plain_len);
    }

    const uint32_t num_blocks = static_cast<uint32_t>(padded_len / 16);
    for (uint32_t b = 0; b < num_blocks; ++b) {
        mhy1EncryptBlock(out_frame.data() + 16 + static_cast<size_t>(b) * 16, keys, b, seed);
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
    const size_t padded_len = ((static_cast<size_t>(hdr.payload_size) + 15) / 16) * 16;
    if (frame_len < 16 + padded_len) {
        return false;
    }

    uint8_t inv_sbox[256];
    uint8_t inv_shift[16];
    if (!buildInvSbox(keys.sbox, inv_sbox) || !buildInvShiftRow(keys.shift_row, inv_shift)) {
        return false;
    }
    uint8_t inv_mul[16];
    for (int i = 0; i < 16; ++i) {
        const uint8_t m = keys.mul[i] ? keys.mul[i] : 1;
        inv_mul[i] = gfInv(m);
    }

    std::vector<uint8_t> work(padded_len);
    if (padded_len > 0) {
        std::memcpy(work.data(), frame + 16, padded_len);
    }

    const uint32_t num_blocks = static_cast<uint32_t>(padded_len / 16);
    for (uint32_t b = 0; b < num_blocks; ++b) {
        mhy1DecryptBlock(
            work.data() + static_cast<size_t>(b) * 16,
            keys,
            inv_sbox,
            inv_shift,
            inv_mul,
            b,
            hdr.seed);
    }

    out_plain.assign(work.begin(), work.begin() + hdr.payload_size);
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
