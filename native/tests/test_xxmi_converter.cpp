#include "../include/xxmi_converter.hpp"
#include "../include/xxmivk_format.hpp"
#include "../include/xxmivk_runtime.hpp"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

namespace fs = std::filesystem;

namespace {

void write_u32_le(std::vector<uint8_t>& buf, size_t off, uint32_t val) {
    std::memcpy(buf.data() + off, &val, sizeof(val));
}

// Create a minimal valid 4x4 DX10 BC7_UNORM_SRGB (DXGI_FORMAT = 99) DDS file.
std::vector<uint8_t> make_bc7_4x4_dds() {
    std::vector<uint8_t> dds(148 + 16, 0);
    std::memcpy(dds.data(), "DDS ", 4);
    write_u32_le(dds, 4, 124);    // dwSize
    write_u32_le(dds, 8, 0x1007); // dwFlags
    write_u32_le(dds, 12, 4);     // dwHeight
    write_u32_le(dds, 16, 4);     // dwWidth
    write_u32_le(dds, 76, 32);    // ddspf.dwSize
    write_u32_le(dds, 80, 0x4);   // DDPF_FOURCC
    std::memcpy(dds.data() + 84, "DX10", 4);
    write_u32_le(dds, 128, 99);   // DXGI_FORMAT_BC7_UNORM_SRGB
    write_u32_le(dds, 132, 3);    // D3D10_RESOURCE_DIMENSION_TEXTURE2D
    write_u32_le(dds, 140, 1);    // arraySize
    // BC7 mode 6 block (bit 6 = 1 -> byte 0 = 0x40) with valid payload bytes
    dds[148] = 0x40;
    return dds;
}

} // namespace

int main(int argc, char** argv) {
    if (argc < 2) {
        std::fprintf(stderr, "Usage: %s <temp_dir>\n", argv[0]);
        return 2;
    }

    const fs::path root(argv[1]);
    const fs::path mod_dir = root / "pc_mod_fixture";
    fs::create_directories(mod_dir);

    {
        std::ofstream vb(mod_dir / "BodyPosition.buf", std::ios::binary);
        std::vector<uint8_t> zeros(40 * 4, 0);
        vb.write(reinterpret_cast<const char*>(zeros.data()), static_cast<std::streamsize>(zeros.size()));
    }
    {
        std::ofstream ib(mod_dir / "BodyA.ib", std::ios::binary);
        std::vector<uint8_t> zeros(4 * 6, 0);
        ib.write(reinterpret_cast<const char*>(zeros.data()), static_cast<std::streamsize>(zeros.size()));
    }
    {
        const auto dds = make_bc7_4x4_dds();
        std::ofstream tex(mod_dir / "BodyADiffuse.dds", std::ios::binary);
        tex.write(reinterpret_cast<const char*>(dds.data()), static_cast<std::streamsize>(dds.size()));
    }

    // Disabled .ini must be skipped
    {
        std::ofstream dis(mod_dir / "DISABLED_backup.ini");
        dis << "[Constants]\n$ignored = 1\n";
    }

    {
        std::ofstream ini(mod_dir / "Mod.ini");
        ini << "[Constants]\n"
            << "global $active = 0\n"
            << "global $swapvar = 0\n\n"
            << "[KeySwap]\n"
            << "key = k\n"
            << "type = cycle\n"
            << "$swapvar = 0, 1, 2\n\n"
            << "[TextureOverrideBodyPos]\n"
            << "hash = 0d02423a\n"
            << "handling = skip\n"
            << "$active = 1\n"
            << "if DRAW_TYPE == 1\n"
            << "  vb0 = ResourceBodyPos\n"
            << "  Draw = 4, 0\n"
            << "endif\n\n"
            << "[TextureOverrideBodyA]\n"
            << "hash = 130fe8a9\n"
            << "match_first_index = 0\n"
            << "match_index_count = 6\n"
            << "if $swapvar == 1\n"
            << "  ib = ResourceBodyIB\n"
            << "  Resource\\ZZMI\\Diffuse = ref ResourceBodyDiffuse\n"
            << "  ps-t3 = ResourceBodyDiffuse\n"
            << "  run = CommandList\\ZZMI\\SetTextures\n"
            << "  drawindexed = 6, 0, 0\n"
            << "endif\n\n"
            << "[ShaderOverrideVLimit]\n"
            << "hash = d3aba5da\n"
            << "override_vertex_count = 4\n"
            << "override_byte_stride = 40\n\n"
            << "[ResourceBodyPos]\ntype = Buffer\nstride = 40\nfilename = BodyPosition.buf\n\n"
            << "[ResourceBodyIB]\ntype = Buffer\nformat = DXGI_FORMAT_R32_UINT\nfilename = BodyA.ib\n\n"
            << "[ResourceBodyDiffuse]\nfilename = BodyADiffuse.dds\n";
    }

    const fs::path bundle_path = root / "bundle.xxmivk";
    const ConvertResult cr = convert_mod_dir_to_xxmivk(
        mod_dir.string(), bundle_path.string(), "zzmi");

    assert(cr.ok);
    assert(cr.assets == 3);
    assert(cr.rules == 3);
    assert(cr.vars == 2); // $active, $swapvar ($ignored skipped!)
    assert(cr.textures_decoded == 1);
    assert(cr.warnings.empty());

    const fs::path manifest_path = root / "active_manifest.json";
    {
        std::ofstream ofs(manifest_path);
        ofs << "{\n"
            << "  \"schema_version\": 1,\n"
            << "  \"package_name\": \"com.HoYoverse.Nap\",\n"
            << "  \"enabled_bundles\": [\n"
            << "    {\"mod_id\": \"pc_mod_fixture\", \"path\": \"" << bundle_path.string() << "\", \"priority\": 0}\n"
            << "  ]\n"
            << "}\n";
    }

    XxmiRuntime rt;
    std::vector<std::string> warnings;
    assert(rt.load_manifest(manifest_path.string(), warnings));
    assert(warnings.empty());

    const RuntimeStats st = rt.get_stats();
    assert(st.loaded_bundles == 1);
    assert(st.total_assets == 3);
    assert(st.total_rules == 3);
    assert(st.total_vars == 2);

    float v = -1.0f;
    assert(rt.get_var(0, 1, v));
    assert(std::fabs(v - 0.0f) < 1e-5f);

    const DrawEvalResult eval_off = rt.evaluate_draw(0x130fe8a9ULL, 6, 0);
    assert(eval_off.matched);
    assert(eval_off.override_ib_asset == 0);
    assert(eval_off.override_tex_asset[3] == 0);

    assert(rt.set_var(0, 1, 1.0f));
    const DrawEvalResult eval_on = rt.evaluate_draw(0x130fe8a9ULL, 6, 0);
    assert(eval_on.matched);
    assert(eval_on.override_ib_asset != 0);
    assert(eval_on.override_tex_asset[3] != 0);

    assert(rt.set_var(0, 1, 2.0f));
    assert(rt.get_var(0, 1, v));
    assert(std::fabs(v - 2.0f) < 1e-5f);

    const std::string vars_json = rt.get_vars_json();
    assert(vars_json.find("\"$swapvar\"") != std::string::npos);
    assert(vars_json.find("\"$ignored\"") == std::string::npos);
    assert(vars_json.find("\"max\":2") != std::string::npos);

    std::printf("OK: C++20 xxmi_converter + BC7 bcdec + XxmiRuntime roundtrip verified\n");
    return 0;
}
