#include "../include/xxmivk_format.hpp"

#include <algorithm>
#include <bit>
#include <cassert>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

int main(int argc, char** argv) {
    if (argc < 2) {
        std::fprintf(stderr, "Usage: %s <bundle.xxmivk>\n", argv[0]);
        return 2;
    }
    int fd = ::open(argv[1], O_RDONLY);
    assert(fd >= 0);

    struct stat st {};
    assert(::fstat(fd, &st) == 0);
    const size_t fsize = static_cast<size_t>(st.st_size);

    void* mapped = ::mmap(nullptr, fsize, PROT_READ, MAP_PRIVATE, fd, 0);
    assert(mapped != MAP_FAILED);
    ::close(fd);

    const auto* base   = static_cast<const uint8_t*>(mapped);
    const auto* hdr    = reinterpret_cast<const XxmiVkHeader*>(base);
    const auto* assets = reinterpret_cast<const AssetEntry*>(base + hdr->asset_table_offset);
    const auto* rules  = reinterpret_cast<const RuleEntry*>(base + hdr->rule_table_offset);
    const auto* insts  = reinterpret_cast<const Instruction*>(base + hdr->bytecode_offset);

    assert(hdr->magic == XXMIVK_MAGIC);
    assert(hdr->version == XXMIVK_VERSION);
    assert((hdr->payload_offset % 16) == 0);

    for (uint32_t i = 0; i < hdr->asset_count; ++i) {
        assert(assets[i].asset_id == i + 1);
        assert((assets[i].data_offset % 16) == 0);
        assert(static_cast<size_t>(assets[i].data_offset) + assets[i].data_size <= fsize);
    }

    uint64_t prev_hash = 0;
    for (uint32_t i = 0; i < hdr->rule_count; ++i) {
        assert(rules[i].match_hash >= prev_hash);
        assert(rules[i].bytecode_start + rules[i].bytecode_len <= hdr->inst_count);
        prev_hash = rules[i].match_hash;
    }
    (void)insts;

    std::printf("OK: C++20 mmap ABI verified (%zu bytes, assets=%u, rules=%u, insts=%u)\n",
                fsize, hdr->asset_count, hdr->rule_count, hdr->inst_count);
    ::munmap(mapped, fsize);
    return 0;
}
