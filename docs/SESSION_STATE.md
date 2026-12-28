# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - `.ini` -> `.xxmivk` compiler (`transpiler/xxmi_transpile.py`) + C++20 `mmap` reader (`native/tests/test_xxmivk_reader.cpp`) ABI parity green.
  - `QLEDAndroid/XXMI-Droid` (`main`, public) CI `build-ndk` green: `libxxmi_vk.so` (`arm64-v8a`, `ShadowHook` v1.1.1, 3 `LOAD` segments verified `>= 0x4000`).
  - Hardened 16 KB ELF alignment gate in `.github/workflows/ci-validate.yml`.
  - Phase 1 Android shell scaffolded in `android/` (`com.xxmidroid.launcher`, `minSdk = 29`, `targetSdk = 35`, `arm64-v8a`, `:ui` + `:game` processes, EMMM2 cobalt-dark top bar, SAF `.xxmivk` importer, atomic `active_manifest.json`, `build-apk` CI job).
- **Next Milestone (Phase 1c)**:
  1. Integrate `NewBlackbox`-based `:game` container host in `GameContainerActivity` / `GameContainerService`.
  2. Validate `libxxmi_vk.so` pre-init hook on an owned Unity Vulkan test APK (`com.xxmidroid.vktest`).
