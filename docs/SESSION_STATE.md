# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - `.ini` → `.xxmivk` compiler (`transpiler/xxmi_transpile.py`) verified against real ZZMI mod `N25 Miku - Robin` (27 rules, 43 assets, 129 bytecode instructions).
  - DDS/BC7/BC6H/JPG → RGBA8/ASTC transcoder (`transpiler/texture_transcoder.py`) verified on all 22/22 textures.
  - C++20 `mmap` reader (`native/tests/test_xxmivk_reader.cpp`) compiled with `-std=c++20 -Wall -Wextra -Werror` and proven 100% ABI-compatible with Python output.
  - `.agent/skills/` populated with 4 XXMI-Droid workflow skills + 7 official upstream REA skills from `morluto/rea` and `smartworldarafath/REA_Skill` (`reverse-engineer-anything` + references, `rea-bug-fix`, `rea-analysis-optimization`, `rea-binary-disassembly`, `rea-game-asset-recovery`, `rea-artifact-format`, `rea-performance-crash-triage`) + `.mcp.json` + token savers (`.antigravityignore`, `.cursorignore`, `.agent/rules/token-saver.md`, `scripts/pack_low_token_diag.ps1`).
- **Next Milestone (Phase 1)**:
  1. Add `native/CMakeLists.txt` targeting `arm64-v8a` with 16 KB page-size linker flag (`-Wl,-z,max-page-size=16384`) and ShadowHook dependency.
  2. Add GitHub Actions Android NDK build job in `.github/workflows/ci-validate.yml`.
  3. Stand up the minimal `NewBlackbox`-based `:game` container shell and verify `libxxmi_vk.so` pre-init hook on an owned Unity Vulkan test APK.
