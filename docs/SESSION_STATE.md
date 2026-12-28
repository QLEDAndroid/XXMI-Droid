# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - `.ini` -> `.xxmivk` compiler (`transpiler/xxmi_transpile.py`) + C++20 `mmap` reader + `XxmiRuntime` + `XxmiIpcHeader` (12B) + `IpcServer` roundtrip green (`python3 -m unittest discover -s tests -v`).
  - Native JNI + Vulkan probe (`native/src/jni_bridge.cpp`): `nativeInitRuntime`, `nativeRunVulkanProbe` (`deviceName`, `apiVersion`, `textureCompressionASTC_LDR`, `astc_hdr`, `gipa_hits`, `gdpa_hits`, `hooks_ok`), `XxmiRuntime` (`blake2b_64` verified `mmap`), and `@xxmi_droid_ipc_<uid>` (`SO_PEERCRED`).
  - `:game` container (`GameContainerActivity`, `XxmiNativeBridge`, `XxmiIpcClient`) + collapsible Look & Options `$var` drawer + 1-tap SAF `ReportExporter` (`xxmi_report.txt`) in both `:game` and `:ui` Health tab.
  - Draft release `dev-0.1.0` tagged on `QLEDAndroid/XXMI-Droid` with `libxxmi_vk.so` and `app-debug.apk`.
- **Next Milestone (Phase 1c / Phase 2)**:
  1. Test `dev-0.1.0` `app-debug.apk` on target Android device and inspect `xxmi_report.txt` (page size, ASTC, ShadowHook hits, IPC self-test).
  2. Integrate `NewBlackbox`-based `:game` container host and Vulkan draw/dispatch bytecode VM (`vkCmdDrawIndexed` / `vkCmdDispatch`).
