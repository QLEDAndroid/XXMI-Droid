# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - Phase 1 hardware verification on Xiaomi Pad 6 (`pipa`, Android 14, Adreno 650) PASSED (`shadowhook init return=0`, `hooks_ok=true`, `ASTC_LDR=true`, `ASTC_HDR=true`, `@xxmi_droid_ipc` PASS).
  - Phase 2A (`dev-0.2.0`):
    - `SHADOWHOOK_STACK_SCOPE()` added to `xxmi_vkGetInstanceProcAddr` and `xxmi_vkGetDeviceProcAddr` for `SHADOWHOOK_MODE_SHARED` proxy re-entrancy.
    - Native C++20 on-device PC mod converter (`xxmi_converter.hpp`/`.cpp`) with vendored MIT `bcdec.h` (BC1-BC7 -> RGBA8, BC6H -> RGBA16F) and JNI `XxmiNativeBridge.nativeConvertModDir(...)`.
    - Android PC-free `.zip` + `.xxmivk` SAF importer (`ModStorage.kt` + `MainActivity.kt`) with Zip Slip canonical-path guard, `Dispatchers.IO` converting progress banner, preview thumbnail detection, and real mod metadata cards.
    - Host C++20 converter + `XxmiRuntime` roundtrip test (`native/tests/test_xxmi_converter.cpp`) passing via `python3 -m unittest discover -s tests -v`.
- **Next Milestone (Phase 2B)**:
  1. Re-test `dev-0.2.0` (`versionCode=3`, `0.2.0-dev`) on Xiaomi Pad 6: verify `gipa_hits >= 10`, `gdpa_hits >= 2`, and import a real PC ZZMI `.zip` mod directly on-device.
  2. Wire Vulkan draw/dispatch bytecode VM (`vkCmdDrawIndexed` / `vkCmdDispatch`) and `NewBlackbox`-based `:game` container host.
