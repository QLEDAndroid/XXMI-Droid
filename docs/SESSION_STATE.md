# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - Phase 1 + 2A + 2B hardware verification on Xiaomi Pad 6 (`pipa`, Android 14, Adreno 650) PASSED.
  - `dev-0.5.0`–`dev-0.6.0`: Shizuku Static `.blk` Engine (`BlkFileService` UID 2000, `libxxmi_blk.so`, `StockBlkGuard`, `BlockEngineDiagnostic`), clean-room ARM64 ELF `Mhy1KeyExtractor` (`mhynewec` 3-round verification), `ShizukuBlkClient` `Mutex`/`StateFlow` + `DeathRecipient`, full-file `sha256File` hotfix checks.
  - `dev-0.7.0` (`versionCode=17`): Milestone 3 Part 1 (`catalog_loader.py` + `zzz_catalog.tsv`, `--low-ram` 4 GB ASTC 6x6 / `max_dim=1024` across Python/C++/JNI/Android, `ini_preset_compiler.py`) + plain-language UI/UX overhaul (`BuildConfig.VERSION_NAME`, color-coded status pills, 1-tap actions, interactive mod cards, expandable Advanced accordion).
  - `dev-0.7.1` (`versionCode=18`, `0.7.1-dev`):
    - **Milestone 3 Part 2 (Mesh, Morph, Rig & Multi-Mod Stacking)**: Added `transpiler/morph_baker.py` (`Shapes.hlsl` + delta baking + normal/tangent renormalization), `transpiler/rig_merger.py` (multi-pass SMR merge + bone-index bounds + weight sum `== 1.0` normalization), `transpiler/mesh_repacker.py` (16B-aligned `ZzzMeshWire` VB/IB + stride validation + AABB, wired via `--repack-meshes`), `transpiler/cab_stacker.py` (deterministic 3-way stock + Mod A + Mod B `.resS` merge + conflict report), and `tests/test_mesh_pipeline.py`.
    - **Xiaomi Pad 6 Tablet Polish & Docs**: Responsive 2-column `LazyVerticalGrid` (`screenWidthDp >= 600`), compact `360.dp` segmented tab bar, `MB`/`KB` size formatting, slot-conflict warnings on mod cards, and refreshed `docs/LAUNCHER_UI.md`.
- **Next Milestone (Phase 2 — Static `.blk` Mod Patcher)**:
  1. Run `dev-0.7.1` (`versionCode=18`, `0.7.1-dev`) Health Check on Xiaomi Pad 6 (`pipa`) and verify all 5 self-test checks against stock `com.HoYoverse.Nap`.
  2. Implement `.blk` bundle patching (`4294967281.blk` generation + `2837526243.blk` index entry rewrite) using the verified `mhy1` keys and literal Kraken frames.
