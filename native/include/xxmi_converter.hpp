#pragma once

#include <cstdint>
#include <string>
#include <vector>

struct ConvertResult {
    bool ok = false;
    uint32_t assets = 0;
    uint32_t rules = 0;
    uint32_t vars = 0;
    uint32_t textures_decoded = 0;
    std::vector<std::string> warnings;
    std::string error_message;
};

ConvertResult convert_mod_dir_to_xxmivk(
    const std::string& input_dir,
    const std::string& output_bundle_path,
    const std::string& target_game,
    bool low_ram_preset = false,
    uint32_t max_tex_dim = 0);
