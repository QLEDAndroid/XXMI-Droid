#pragma once

#include "xxmivk_format.hpp"

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

struct LoadedBundle {
    std::string mod_id;
    std::string path;
    void* mapped = nullptr;
    size_t mapped_size = 0;

    const XxmiVkHeader* header = nullptr;
    const AssetEntry* assets = nullptr;
    const VarEntry* vars = nullptr;
    const RuleEntry* rules = nullptr;
    const Instruction* insts = nullptr;
    const char* strtab = nullptr;
    uint32_t strtab_size = 0;

    std::unique_ptr<std::atomic<float>[]> var_values;
    uint32_t var_count = 0;
};

struct RuntimeStats {
    uint32_t loaded_bundles = 0;
    uint32_t total_assets = 0;
    uint32_t total_rules = 0;
    uint32_t total_vars = 0;
};

class XxmiRuntime {
public:
    XxmiRuntime() = default;
    ~XxmiRuntime();

    XxmiRuntime(const XxmiRuntime&) = delete;
    XxmiRuntime& operator=(const XxmiRuntime&) = delete;

    // Parses active_manifest.json, mmaps enabled .xxmivk bundles, and verifies
    // magic, version, bounds, and BLAKE2b-64 payload_checksum.
    bool load_manifest(const std::string& manifest_path, std::vector<std::string>& out_warnings);

    // Loads a single .xxmivk file directly (used by unit tests and single-bundle harness).
    bool load_single_bundle(const std::string& mod_id, const std::string& bundle_path, std::string& out_error);

    void unload_all();

    // Lock-free atomic $var update (safe from IPC thread while render thread reads).
    bool set_var(uint16_t bundle_idx, uint16_t var_id, float value);
    bool get_var(uint16_t bundle_idx, uint16_t var_id, float& out_value) const;

    RuntimeStats get_stats() const;
    std::string get_vars_json() const;

    static uint64_t blake2b_64(const uint8_t* data, size_t len);

private:
    bool map_and_verify_bundle(
        const std::string& mod_id,
        const std::string& bundle_path,
        LoadedBundle& out_bundle,
        std::string& out_error);

    mutable std::mutex mu_;
    std::vector<std::unique_ptr<LoadedBundle>> bundles_;
};
