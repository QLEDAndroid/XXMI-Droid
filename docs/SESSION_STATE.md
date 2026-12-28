# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - Phase 1 + 2A + 2B hardware verification on Xiaomi Pad 6 (`pipa`, Android 14, Adreno 650) PASSED.
  - `dev-0.5.0`–`dev-0.6.0`: Shizuku Static `.blk` Engine (`BlkFileService` UID 2000, `libxxmi_blk.so`, `StockBlkGuard`, `BlockEngineDiagnostic`), clean-room ARM64 ELF `Mhy1KeyExtractor`, `ShizukuBlkClient` `Mutex`/`StateFlow` + `DeathRecipient`, full-file `sha256File` hotfix checks.
  - `dev-0.7.0` (`versionCode=17`): Milestone 3 Part 1 (`catalog_loader.py` + `zzz_catalog.tsv`, `--low-ram` 4 GB ASTC, `ini_preset_compiler.py`) + plain-language UI/UX overhaul.
  - `dev-0.7.1` (`versionCode=18`): Milestone 3 Part 2 (`morph_baker.py`, `rig_merger.py`, `mesh_repacker.py`, `cab_stacker.py`, `test_mesh_pipeline.py`) + Xiaomi Pad 6 2-column tablet layout.
  - `dev-0.8.0` (`versionCode=19`, `0.8.0-dev`):
    - **Milestone 4 (QoL, Patch Resilience & UI/UX Polish)**: Added per-game **Mod Loadouts** (`loadouts.json` + `Clean Stock (All Off)` + chip bar), **OTA Catalog Updater** (`CatalogUpdater.kt` HTTPS + TSV/SHA-256 validation + atomic swap), **Pre-Launch Mod Health Inspector** (`PreLaunchInspector.kt` `READY`/`WARN`/`BLOCK` + guided 1-tap repair/conflict/Shizuku dialogs), search & character/slot filter chips, custom `thumb.webp` photo picker, visual game switcher tiles (`ZZZ`, `GI`, `HSR`, `WuWa`, `Test`) with active counts, and 3-step empty-state onboarding.
- **Next Milestone (Phase 2 — Static `.blk` Mod Patcher)**:
  1. Run `dev-0.8.0` (`versionCode=19`, `0.8.0-dev`) Health Check on Xiaomi Pad 6 (`pipa`) and verify all 5 self-test checks against stock `com.HoYoverse.Nap`.
  2. Implement `.blk` bundle patching (`4294967281.blk` generation + `2837526243.blk` index entry rewrite) using the verified `mhy1` keys and literal Kraken frames.
