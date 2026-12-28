#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace xxmi::blk {

constexpr size_t kOodleLiteralMaxChunk = 262144; // 256 KiB (0x40000)

struct Mhy1Keys {
    uint8_t shift_row[48]{};
    uint8_t key[8]{};
    uint8_t mul[8]{};
    uint8_t sbox[1024]{};
    uint8_t stream_key[256]{};
};

struct Mhy1HeaderInfo {
    bool valid_magic = false;
    uint32_t payload_size = 0;
    uint32_t flags = 0;
    uint32_t seed = 0;
};

uint64_t xxh64(const uint8_t* data, size_t len, uint64_t seed = 0);

bool mhy1ParseHeader(const uint8_t* frame, size_t frame_len, Mhy1HeaderInfo& out);

bool mhy1EncryptFrame(
    const uint8_t* plain,
    size_t plain_len,
    const Mhy1Keys& keys,
    uint32_t seed,
    std::vector<uint8_t>& out_frame);

bool mhy1DecryptFrame(
    const uint8_t* frame,
    size_t frame_len,
    const Mhy1Keys& keys,
    std::vector<uint8_t>& out_plain);

bool oodleDecode(
    const uint8_t* compressed,
    size_t compressed_len,
    size_t uncompressed_size,
    std::vector<uint8_t>& out_plain);

bool oodleWriteLiteralFrames(
    const uint8_t* raw,
    size_t raw_len,
    std::vector<uint8_t>& out_compressed);

std::string probeBundleIndexJson(const uint8_t* data, size_t len);

} // namespace xxmi::blk
