#include "xxmi_blk.hpp"

#include <cassert>
#include <cstdint>
#include <cstring>
#include <iostream>
#include <numeric>
#include <string>
#include <vector>

namespace {

void writeU32LE(std::vector<uint8_t>& buf, size_t off, uint32_t v) {
    std::memcpy(buf.data() + off, &v, sizeof(v));
}

void writeU64LE(std::vector<uint8_t>& buf, size_t off, uint64_t v) {
    std::memcpy(buf.data() + off, &v, sizeof(v));
}

void testXxh64() {
    const uint64_t empty_h = xxmi::blk::xxh64(nullptr, 0, 0);
    assert(empty_h == 0xEF46DB3751D8E999ULL);

    const char* abc = "abc";
    const uint64_t abc_h = xxmi::blk::xxh64(reinterpret_cast<const uint8_t*>(abc), 3, 0);
    assert(abc_h == 0x44BC2CF5AD770999ULL);

    std::vector<uint8_t> long_buf(256);
    std::iota(long_buf.begin(), long_buf.end(), 0);
    const uint64_t h1 = xxmi::blk::xxh64(long_buf.data(), long_buf.size(), 0x12345678ULL);
    const uint64_t h2 = xxmi::blk::xxh64(long_buf.data(), long_buf.size(), 0x12345678ULL);
    assert(h1 == h2 && h1 != 0);
    std::cout << "[PASS] testXxh64\n";
}

void testMhy1RoundTrip() {
    xxmi::blk::Mhy1Keys keys;
    for (int r = 0; r < 3; ++r) {
        for (int i = 0; i < 16; ++i) {
            keys.shift_row[r * 16 + i] = static_cast<uint8_t>((i * (5 + r * 2) + 3 + r) & 15);
        }
    }
    for (int i = 0; i < 8; ++i) {
        keys.key[i] = static_cast<uint8_t>(0xA5 ^ (i * 17));
        keys.mul[i] = static_cast<uint8_t>((i * 2 + 1) | 1);
    }
    for (int k = 0; k < 4; ++k) {
        for (int i = 0; i < 256; ++i) {
            keys.sbox[k * 256 + i] = static_cast<uint8_t>((i * (167 + k * 2) + 43 + k * 13) & 255);
        }
    }
    for (int i = 0; i < 256; ++i) {
        keys.stream_key[i] = static_cast<uint8_t>((0x3C + i * 11) & 255);
    }

    const std::string msg = "mhy1-static-blk-engine-roundtrip-payload-0123456789abcdef";
    std::vector<uint8_t> frame;
    assert(xxmi::blk::mhy1EncryptFrame(
        reinterpret_cast<const uint8_t*>(msg.data()),
        msg.size(),
        keys,
        0xDEADBEEFU,
        frame));

    xxmi::blk::Mhy1HeaderInfo hdr;
    assert(xxmi::blk::mhy1ParseHeader(frame.data(), frame.size(), hdr));
    assert(hdr.valid_magic);
    assert(hdr.payload_size == msg.size());
    assert(hdr.seed == 0xDEADBEEFU);

    std::vector<uint8_t> plain;
    assert(xxmi::blk::mhy1DecryptFrame(frame.data(), frame.size(), keys, plain));
    assert(plain.size() == msg.size());
    assert(std::memcmp(plain.data(), msg.data(), msg.size()) == 0);
    std::cout << "[PASS] testMhy1RoundTrip\n";
}

void testOodleLiteralRoundTrip() {
    // 600 KiB payload -> 3 Kraken literal frames (256 KiB, 256 KiB, 88 KiB)
    const size_t total = 600 * 1024 + 137;
    std::vector<uint8_t> raw(total);
    for (size_t i = 0; i < total; ++i) {
        raw[i] = static_cast<uint8_t>((i * 31 + (i >> 8)) & 0xFF);
    }

    std::vector<uint8_t> compressed;
    assert(xxmi::blk::oodleWriteLiteralFrames(raw.data(), raw.size(), compressed));
    // 3 chunks -> 3 * 2 header bytes
    assert(compressed.size() == total + 6);
    assert(compressed[0] == 0xCC && compressed[1] == 0x06);
    assert(compressed[2 + xxmi::blk::kOodleLiteralMaxChunk] == 0x4C);
    assert(compressed[2 + xxmi::blk::kOodleLiteralMaxChunk + 1] == 0x06);

    std::vector<uint8_t> decoded;
    assert(xxmi::blk::oodleDecode(compressed.data(), compressed.size(), total, decoded));
    assert(decoded.size() == raw.size());
    assert(decoded == raw);
    std::cout << "[PASS] testOodleLiteralRoundTrip (" << total << " bytes)\n";
}

void testBundleIndexProbe() {
    // Construct a synthetic NapAssetBundleIndexAsset buffer with stride = 32
    const uint32_t count = 48;
    const size_t stride = 32;
    const char* marker = "NapAssetBundleIndexAsset";
    std::vector<uint8_t> buf(64 + 4 + count * stride, 0);
    std::memcpy(buf.data() + 12, marker, std::strlen(marker));

    const size_t table_off = 64;
    writeU32LE(buf, table_off, count);
    const size_t arr = table_off + 4;
    for (uint32_t i = 0; i < count; ++i) {
        const size_t row = arr + i * stride;
        writeU32LE(buf, row + 0, i);                                  // slot
        writeU32LE(buf, row + 4, i % 5);                              // deps
        writeU64LE(buf, row + 8, 0x1000000000ULL + i * 0x1234567ULL); // xxh64
        writeU64LE(buf, row + 16, 0x50000ULL + i * 4096ULL);          // offset
        writeU64LE(buf, row + 24, 0x200000000ULL + i);                // logical_id
    }

    const std::string json = xxmi::blk::probeBundleIndexJson(buf.data(), buf.size());
    assert(json.find("\"found\":true") != std::string::npos);
    assert(json.find("\"entry_count\":48") != std::string::npos);
    assert(json.find("\"stride\":32") != std::string::npos);
    std::cout << "[PASS] testBundleIndexProbe: " << json << "\n";
}

} // namespace

int main() {
    testXxh64();
    testMhy1RoundTrip();
    testOodleLiteralRoundTrip();
    testBundleIndexProbe();
    std::cout << "ALL XXMI_BLK NATIVE TESTS PASSED\n";
    return 0;
}
