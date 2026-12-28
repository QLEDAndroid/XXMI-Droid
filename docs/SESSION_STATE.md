# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - `.ini` -> `.xxmivk` compiler (`transpiler/xxmi_transpile.py`) + C++20 `mmap` reader + `XxmiRuntime` + `XxmiIpcHeader` (12B) + concurrent multi-client `IpcServer` roundtrip green (`python3 -m unittest discover -s tests -v`).
  - `dev-0.1.2` fix: `libshadowhook_nothing.so` built & packaged (`arm64-v8a`, 16 KB aligned `>= 0x4000`) to resolve Android 14 `ShadowHook` errno 12 (`Init linker mod failed`), plus deterministic `android/app/dev-debug.keystore` for in-place APK upgrades.
- **Next Milestone (Phase 1c / Phase 2)**:
  1. Re-test `dev-0.1.2` `app-debug.apk` on Xiaomi 23043RP34G (Android 14, Adreno 650) and verify `hooks_ok=true`, `gipa_hits > 0`, `gdpa_hits > 0`.
  2. Integrate `NewBlackbox`-based `:game` container host and Vulkan draw/dispatch bytecode VM (`vkCmdDrawIndexed` / `vkCmdDispatch`).
