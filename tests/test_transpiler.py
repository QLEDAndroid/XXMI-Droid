import json
import shutil
import struct
import subprocess
import tempfile
import unittest
from pathlib import Path
from PIL import Image

from transpiler.catalog_loader import load_catalog
from transpiler.ini_preset_compiler import compile_ini_presets
from transpiler.xxmi_transpile import compile_mod_to_xxmivk, main as transpile_main

ROOT = Path(__file__).resolve().parent.parent


class TestHybridTranspilerAndCppABI(unittest.TestCase):
    def test_compile_and_verify_with_cpp20_mmap_reader(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            mod_dir = Path(tmp) / "sample_mod"
            mod_dir.mkdir()
            (mod_dir / "Pos.buf").write_bytes(b"\x00" * (40 * 4))
            (mod_dir / "Blend.buf").write_bytes(b"\x00" * (32 * 4))
            (mod_dir / "MeshA.ib").write_bytes(b"\x00" * (4 * 6))
            Image.new("RGBA", (16, 16), (255, 0, 128, 255)).save(mod_dir / "Diffuse.png")

            ini = mod_dir / "Sample.ini"
            ini.write_text(
                "[Constants]\n"
                "global $active = 0\n\n"
                "[TextureOverrideSampleBlend]\n"
                "hash = 0d02423a\n"
                "handling = skip\n"
                "$active = 1\n"
                "if DRAW_TYPE == 2 || DRAW_TYPE == 4\n"
                "  vb2 = ResourceBlend\n"
                "  checktextureoverride = ib\n"
                "elif DRAW_TYPE == 1\n"
                "  vb0 = ResourcePos\n"
                "  Draw = 4, 0\n"
                "endif\n\n"
                "[TextureOverrideSampleA]\n"
                "hash = 130fe8a9\n"
                "match_first_index = 0\n"
                "match_index_count = 6\n"
                "ib = ResourceIB\n"
                "Resource\\ZZMI\\Diffuse = ref ResourceDiffuse\n"
                "ps-t3 = ResourceDiffuse\n"
                "run = CommandList\\ZZMI\\SetTextures\n"
                "drawindexed = 6, 0, 0\n\n"
                "[TextureOverrideSampleVLimit]\n"
                "hash = d3aba5da\n"
                "override_vertex_count = 4\n"
                "override_byte_stride = 40\n\n"
                "[ResourcePos]\ntype = Buffer\nstride = 40\nfilename = Pos.buf\n"
                "[ResourceBlend]\ntype = Buffer\nstride = 32\nfilename = Blend.buf\n"
                "[ResourceIB]\ntype = Buffer\nformat = DXGI_FORMAT_R32_UINT\nfilename = MeshA.ib\n"
                "[ResourceDiffuse]\nfilename = Diffuse.png\n",
                encoding="utf-8",
            )

            out_bin = Path(tmp) / "sample.xxmivk"
            summary = compile_mod_to_xxmivk(ini, out_bin, tex_mode="rgba8")
            self.assertEqual(summary["assets"], 4)
            self.assertEqual(summary["rules"], 3)
            self.assertEqual(summary["warnings"], [])

            if shutil.which("g++"):
                reader_bin = Path(tmp) / "test_reader"
                subprocess.run(
                    [
                        "g++", "-std=c++20", "-O2", "-Wall", "-Wextra", "-Werror",
                        str(ROOT / "native/tests/test_xxmivk_reader.cpp"),
                        "-o", str(reader_bin),
                    ],
                    check=True,
                )
                res = subprocess.run([str(reader_bin), str(out_bin)], check=True, capture_output=True, text=True)
                self.assertIn("OK: C++20 mmap ABI verified", res.stdout)

                rt_bin = Path(tmp) / "test_runtime_ipc"
                subprocess.run(
                    [
                        "g++", "-std=c++20", "-O2", "-Wall", "-Wextra", "-Werror", "-pthread",
                        str(ROOT / "native/tests/test_xxmivk_runtime_ipc.cpp"),
                        str(ROOT / "native/src/xxmivk_runtime.cpp"),
                        str(ROOT / "native/src/ipc_server.cpp"),
                        "-o", str(rt_bin),
                    ],
                    check=True,
                )
                rt_res = subprocess.run([str(rt_bin), str(out_bin)], check=True, capture_output=True, text=True)
                self.assertIn("OK: C++20 XxmiRuntime + XxmiIpcHeader + IPC roundtrip verified", rt_res.stdout)

    def test_cpp20_native_converter_and_bc7_roundtrip(self) -> None:
        if not shutil.which("g++"):
            self.skipTest("g++ not available")
        with tempfile.TemporaryDirectory() as tmp:
            conv_bin = Path(tmp) / "test_converter"
            subprocess.run(
                [
                    "g++", "-std=c++20", "-O2", "-Wall", "-Wextra", "-Werror",
                    str(ROOT / "native/tests/test_xxmi_converter.cpp"),
                    str(ROOT / "native/src/xxmi_converter.cpp"),
                    str(ROOT / "native/src/xxmivk_runtime.cpp"),
                    "-o", str(conv_bin),
                ],
                check=True,
            )
            res = subprocess.run([str(conv_bin), tmp], check=True, capture_output=True, text=True)
            self.assertIn("OK: C++20 xxmi_converter + BC7 bcdec + XxmiRuntime roundtrip verified", res.stdout)

    def test_tsv_catalog_lookup_and_json_fallback(self) -> None:
        tsv_path = ROOT / "config/hash_maps/zzz_catalog.tsv"
        json_path = ROOT / "config/hash_maps/zzmi_robin_skeleton.json"
        idx = load_catalog(tsv_path, fallback_json_path=json_path)
        self.assertGreaterEqual(len(idx), 8)

        hit = idx.lookup("0x0D02423A")
        self.assertIsNotNone(hit)
        assert hit is not None
        self.assertEqual(hit.bundle_id, "2837526243")
        self.assertEqual(hit.character_slot, "Robin/Hair")

        # Direct JSON fallback compatibility
        json_only = load_catalog(json_path)
        jhit = json_only.lookup("d3aba5da")
        self.assertIsNotNone(jhit)
        assert jhit is not None
        self.assertEqual(jhit.asset_type, "VERTEX_LIMIT_RAISE")

        with tempfile.TemporaryDirectory() as tmp:
            mod_dir = Path(tmp) / "cat_mod"
            mod_dir.mkdir()
            (mod_dir / "Pos.buf").write_bytes(b"\x00" * 40)
            ini = mod_dir / "Cat.ini"
            ini.write_text(
                "[TextureOverrideHair]\n"
                "hash = 0d02423a\n"
                "vb0 = ResourcePos\n"
                "[ResourcePos]\ntype = Buffer\nstride = 40\nfilename = Pos.buf\n",
                encoding="utf-8",
            )
            out_bin = Path(tmp) / "cat.xxmivk"
            summary = compile_mod_to_xxmivk(ini, out_bin, tex_mode="rgba8", catalog_path=tsv_path)
            self.assertEqual(summary["target_bundle_tags"], ["2837526243"])
            self.assertEqual(len(summary["catalog_matches"]), 1)
            self.assertEqual(summary["catalog_matches"][0]["character_slot"], "Robin/Hair")

    def test_low_ram_preset_downscales_textures(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            mod_dir = Path(tmp) / "lowram_mod"
            mod_dir.mkdir()
            Image.new("RGBA", (2048, 1536), (10, 20, 30, 255)).save(mod_dir / "BigDiffuse.png")
            ini = mod_dir / "LowRam.ini"
            ini.write_text(
                "[TextureOverrideTex]\n"
                "hash = 130fe8a9\n"
                "ps-t3 = ResourceBig\n"
                "[ResourceBig]\nfilename = BigDiffuse.png\n",
                encoding="utf-8",
            )
            out_bin = Path(tmp) / "lowram.xxmivk"
            rc = transpile_main([
                "--ini", str(ini),
                "--out", str(out_bin),
                "--tex-mode", "rgba8",
                "--low-ram",
            ])
            self.assertEqual(rc, 0)
            data = out_bin.read_bytes()
            # Asset table starts at offset 64; w_or_s at +12, h_or_c at +16 in 48B AssetEntry
            w, h = struct.unpack_from("<II", data, 64 + 12)
            self.assertEqual((w, h), (1024, 768))

    def test_static_ini_preset_compiler(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            ini = Path(tmp) / "Outfit.ini"
            out_json = Path(tmp) / "presets.json"
            ini.write_text(
                "[Constants]\n"
                "global $outfit = 0\n"
                "global persist $glasses = 1\n\n"
                "[KeyOutfit]\n"
                "key = k\n"
                "type = cycle\n"
                "$outfit = 0, 1, 2\n\n"
                "[KeyGlasses]\n"
                "key = g\n"
                "type = toggle\n"
                "$glasses = 0, 1\n",
                encoding="utf-8",
            )
            manifest = compile_ini_presets(ini, out_json)
            self.assertTrue(out_json.is_file())
            parsed = json.loads(out_json.read_text(encoding="utf-8"))
            self.assertEqual(len(parsed["toggle_groups"]), 2)
            self.assertEqual(parsed["toggle_groups"][0]["label"], "Outfit")
            self.assertEqual(parsed["toggle_groups"][1]["label"], "Glasses")
            labels = [p["label"] for p in manifest["presets"]]
            self.assertIn("Default", labels)
            self.assertIn("Outfit 2", labels)
            self.assertIn("Glasses: Off", labels)


if __name__ == "__main__":
    unittest.main()
