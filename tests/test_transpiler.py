import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from PIL import Image

from transpiler.xxmi_transpile import compile_mod_to_xxmivk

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


if __name__ == "__main__":
    unittest.main()
