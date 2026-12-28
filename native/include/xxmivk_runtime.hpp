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

struct DrawEvalResult {
    bool matched = false;
    bool skip_draw = false;
    uint32_t override_ib_asset = 0;
    uint32_t override_vb_asset[4] = {0, 0, 0, 0};
    uint32_t override_tex_asset[8] = {0, 0, 0, 0, 0, 0, 0, 0};
};

struct RuntimeStats {
    uint32_t loaded_bundles = 0;
    uint32_t total_assets = 0;
    uint32_t total_rules = 0;
    uint32_t total_vars = 0;
    uint64_t draws_seen = 0;
    uint64_t draws_matched = 0;
    uint64_t draws_skipped = 0;
    uint64_t dispatches_seen = 0;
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

    // Evaluates 8-byte bytecode rules for a Vulkan draw call against live atomic $vars.
    DrawEvalResult evaluate_draw(uint64_t target_hash, uint32_t index_count, uint32_t first_index);
    void record_dispatch() { dispatches_seen_.fetch_add(1, std::memory_order_relaxed); }

    RuntimeStats get_stats() const;
    std::string get_vars_json() const;
    int64_t launcher_uid() const { return launcher_uid_.load(std::memory_order_relaxed); }
    bool has_rules() const { return has_rules_.load(std::memory_order_acquire); }

    static uint64_t blake2b_64(const uint8_t* data, size_t len);

private:
    bool map_and_verify_bundle(
        const std::string& mod_id,
        const std::string& bundle_path,
        LoadedBundle& out_bundle,
        std::string& out_error);

    mutable std::mutex mu_;
    std::vector<std::unique_ptr<LoadedBundle>> bundles_;
    std::atomic<bool> has_rules_{false};
    std::atomic<int64_t> launcher_uid_{-1};
    std::atomic<uint64_t> draws_seen_{0};
    std::atomic<uint64_t> draws_matched_{0};
    std::atomic<uint64_t> draws_skipped_{0};
    std::atomic<uint64_t> dispatches_seen_{0};
};
