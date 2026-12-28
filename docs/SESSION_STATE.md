# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - Phase 1 + 2A + 2B hardware verification on Xiaomi Pad 6 (`pipa`, Android 14, Adreno 650) PASSED.
  - `dev-0.5.0`–`dev-0.6.0`: Shizuku Static `.blk` Engine (`BlkFileService` UID 2000, `libxxmi_blk.so`, `StockBlkGuard`, `BlockEngineDiagnostic`), clean-room ARM64 ELF `Mhy1KeyExtractor`, `ShizukuBlkClient` `Mutex`/`StateFlow` + `DeathRecipient`, full-file `sha256File` hotfix checks.
  - `dev-0.7.0`–`dev-0.7.1`: Milestone 3 (`catalog_loader.py`, `--low-ram` ASTC, `ini_preset_compiler.py`, `morph_baker.py`, `rig_merger.py`, `mesh_repacker.py`, `cab_stacker.py`) + Xiaomi Pad 6 2-column tablet layout.
  - `dev-0.8.0` (`versionCode=19`): Milestone 4 (per-game Mod Loadouts, `CatalogUpdater.kt` OTA catalog, `PreLaunchInspector.kt`, search/filter chips, custom `thumb.webp`, visual game switcher tiles, 3-step onboarding).
  - `dev-0.8.1` (`versionCode=20`, `0.8.1-dev`):
    - **UI/UX Polish Pass**: Semantic `EmeraldSafe` subtle styling on `Restore Original Files` when `CLEAN_STOCK`, balanced tablet 2-column Health layout with `widthIn(max = 560.dp)` buttons, `72.dp` bottom clearance above `SnackbarHost`, auto-focused Save Loadout dialog with blank-name validation and active mod/preset count subtitle, and clickable `N warn` badge modal.
- **Next Milestone (Phase 2 — Static `.blk` Mod Patcher)**:
  1. Run `dev-0.8.1` (`versionCode=20`, `0.8.1-dev`) Health Check on Xiaomi Pad 6 (`pipa`) and verify all 5 self-test checks against stock `com.HoYoverse.Nap`.
  2. Implement `.blk` bundle patching (`4294967281.blk` generation + `2837526243.blk` index entry rewrite) using the verified `mhy1` keys and literal Kraken frames.
