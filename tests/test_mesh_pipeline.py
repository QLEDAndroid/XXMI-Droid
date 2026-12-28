import math
import struct
import tempfile
import unittest
from pathlib import Path

from transpiler.cab_stacker import CabAssetEntry, ModStackEntry, plan_three_way_cab_merge
from transpiler.mesh_repacker import repack_index_buffer, repack_vertex_buffer
from transpiler.morph_baker import MorphDelta, bake_morph_deltas, parse_shapes_hlsl
from transpiler.rig_merger import SmrPassStream, merge_smr_passes
from transpiler.xxmi_transpile import compile_mod_to_xxmivk


class TestMeshPipeline(unittest.TestCase):
    def test_morph_baker_applies_weights_and_renormalizes(self) -> None:
        hlsl = (
            "#define SHAPE_COUNT 2\n"
            "#define SHAPE_SMILE 0\n"
            "static const float weight_smile = 0.5;\n"
        )
        meta = parse_shapes_hlsl(hlsl)
        self.assertEqual(meta.shape_count, 2)
        self.assertAlmostEqual(meta.default_weights["smile"], 0.5)

        # 2 vertices, stride 36: pos(3f) + norm(3f) + tan(3f)
        v0 = struct.pack("<9f", 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0, 0.0)
        v1 = struct.pack("<9f", 1.0, 2.0, 3.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0)
        vb = v0 + v1

        deltas = {
            "smile": [
                MorphDelta(
                    vertex_index=0,
                    d_pos=(2.0, 0.0, 0.0),
                    d_norm=(1.0, 0.0, 0.0),
                    d_tan=(0.0, 1.0, 0.0),
                )
            ]
        }
        baked, report = bake_morph_deltas(vb, stride=36, shape_deltas=deltas, weights=meta.default_weights)
        self.assertEqual(report.vertices_modified, 1)
        self.assertEqual(report.applied_shapes, ["smile"])

        px, py, pz, nx, ny, nz, tx, ty, tz = struct.unpack_from("<9f", baked, 0)
        self.assertAlmostEqual(px, 1.0)
        self.assertAlmostEqual(py, 0.0)
        self.assertAlmostEqual(pz, 0.0)
        self.assertAlmostEqual(math.sqrt(nx * nx + ny * ny + nz * nz), 1.0, places=5)
        self.assertAlmostEqual(math.sqrt(tx * tx + ty * ty + tz * tz), 1.0, places=5)

    def test_smr_rig_merger_normalizes_weights_and_clamps_oob_bones(self) -> None:
        # Pass A: 2 verts, Pass B: 1 vert
        vb_a = struct.pack("<3f", 0.0, 0.0, 0.0) + struct.pack("<3f", 1.0, 0.0, 0.0)
        blend_a = (
            struct.pack("<4f4I", 2.0, 2.0, 0.0, 0.0, 1, 2, 0, 0) +
            struct.pack("<4f4I", 0.5, 0.5, 0.0, 0.0, 0, 99, 0, 0)  # bone 99 OOB for bone_count=16
        )
        ib_a = struct.pack("<3H", 0, 1, 0)

        vb_b = struct.pack("<3f", 0.0, 1.0, 0.0)
        blend_b = struct.pack("<4f4I", 0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0)  # all zero -> fallback (1,0,0,0)
        ib_b = struct.pack("<3I", 0, 0, 0)

        merged = merge_smr_passes([
            SmrPassStream("PassA", vb_a, 12, blend_a, 32, ib_a, index_elem_size=2, bone_count=16),
            SmrPassStream("PassB", vb_b, 12, blend_b, 32, ib_b, index_elem_size=4, bone_count=16),
        ])
        self.assertEqual(merged.report.passes_merged, 2)
        self.assertEqual(merged.report.total_vertices, 3)
        self.assertEqual(merged.report.total_indices, 6)
        self.assertEqual(merged.report.out_of_bounds_bones, 1)
        self.assertEqual(merged.report.weights_normalized, 3)

        # Verify all merged vertex weights sum to 1.0
        for i in range(3):
            w0, w1, w2, w3, i0, i1, i2, i3 = struct.unpack_from("<4f4I", merged.blend_data, i * 32)
            self.assertAlmostEqual(w0 + w1 + w2 + w3, 1.0, places=5)
            self.assertTrue(all(0 <= idx < 16 for idx in (i0, i1, i2, i3)))

        # Pass B index 0 must be shifted by base_vertex=2
        b_indices = struct.unpack_from("<3I", merged.index_data, 3 * 4)
        self.assertEqual(b_indices, (2, 2, 2))

    def test_mesh_repacker_alignment_aabb_and_transpiler_stage(self) -> None:
        vb = struct.pack("<3f", -1.0, 2.0, -3.0) + struct.pack("<3f", 4.0, -5.0, 6.0)  # 24 bytes -> aligns to 32
        rep_vb = repack_vertex_buffer(vb, stride=12)
        self.assertEqual(rep_vb.vertex_count, 2)
        self.assertEqual(rep_vb.aligned_bytes, 32)
        self.assertEqual(rep_vb.bbox_min, (-1.0, -5.0, -3.0))
        self.assertEqual(rep_vb.bbox_max, (4.0, 2.0, 6.0))

        with self.assertRaises(ValueError):
            repack_vertex_buffer(b"\x00" * 10, stride=12)

        ib = struct.pack("<3H", 0, 1, 0)  # 6 bytes -> aligns to 16
        rep_ib = repack_index_buffer(ib, elem_size=2, vertex_count=2)
        self.assertEqual(rep_ib.index_count, 3)
        self.assertEqual(rep_ib.aligned_bytes, 16)

        with tempfile.TemporaryDirectory() as tmp:
            mod_dir = Path(tmp) / "repack_mod"
            mod_dir.mkdir()
            (mod_dir / "Pos.buf").write_bytes(vb)
            (mod_dir / "Mesh.ib").write_bytes(struct.pack("<3I", 0, 1, 0))
            ini = mod_dir / "Mod.ini"
            ini.write_text(
                "[TextureOverrideMesh]\n"
                "hash = 0d02423a\n"
                "vb0 = ResourcePos\n"
                "ib = ResourceIB\n"
                "[ResourcePos]\ntype = Buffer\nstride = 12\nfilename = Pos.buf\n"
                "[ResourceIB]\ntype = Buffer\nformat = DXGI_FORMAT_R32_UINT\nfilename = Mesh.ib\n",
                encoding="utf-8",
            )
            summary = compile_mod_to_xxmivk(ini, Path(tmp) / "out.xxmivk", tex_mode="rgba8", repack_meshes=True)
            self.assertTrue(summary["repack_meshes"])
            self.assertEqual(len(summary["mesh_bounds"]), 1)
            self.assertEqual(summary["mesh_bounds"][0]["bbox_min"], [-1.0, -5.0, -3.0])

    def test_three_way_cab_stacker_clean_and_conflict(self) -> None:
        stock = [
            CabAssetEntry("0d02423a", "Robin/Hair", ress_offset=0, ress_size=100),
            CabAssetEntry("4a39cf87", "Robin/Body", ress_offset=100, ress_size=200),
        ]

        # Clean merge: Mod A touches Hair, Mod B touches Body
        mod_a = ModStackEntry(
            mod_id="mod_a",
            display_name="Hair Mod",
            priority=0,
            assets=[CabAssetEntry("0d02423a", "Robin/Hair", ress_offset=0, ress_size=50)],
        )
        mod_b = ModStackEntry(
            mod_id="mod_b",
            display_name="Body Mod",
            priority=1,
            assets=[CabAssetEntry("4a39cf87", "Robin/Body", ress_offset=0, ress_size=64)],
        )
        clean_plan = plan_three_way_cab_merge(stock, [mod_a, mod_b])
        self.assertTrue(clean_plan.ok)
        self.assertEqual(clean_plan.conflicts, [])
        self.assertEqual(len(clean_plan.placements), 2)
        self.assertEqual(clean_plan.placements[0].offset, 304)  # align16(300)
        self.assertEqual(clean_plan.placements[1].offset, 368)  # align16(304 + 50 = 354)

        # Conflict merge: Mod C also targets Robin/Hair & 0d02423a
        mod_c = ModStackEntry(
            mod_id="mod_c",
            display_name="Alt Hair Mod",
            priority=2,
            assets=[CabAssetEntry("0d02423a", "Robin/Hair", ress_offset=0, ress_size=40)],
        )
        conflict_plan = plan_three_way_cab_merge(stock, [mod_a, mod_c])
        self.assertFalse(conflict_plan.ok)
        ctypes = {c.conflict_type for c in conflict_plan.conflicts}
        self.assertIn("ASSET_HASH_OVERLAP", ctypes)
        self.assertIn("CHARACTER_SLOT_OVERLAP", ctypes)


if __name__ == "__main__":
    unittest.main()
