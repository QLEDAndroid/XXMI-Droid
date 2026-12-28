# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - `.ini` -> `.xxmivk` compiler (`transpiler/xxmi_transpile.py`) + C++20 `mmap` reader + `XxmiRuntime` + `XxmiIpcHeader` (12B) + concurrent multi-client `IpcServer` roundtrip green (`python3 -m unittest discover -s tests -v`).
  - `dev-0.1.1` hotfix: concurrent `IpcServer` (detached thread per `SO_PEERCRED`-verified client), `1500ms` `LocalSocket.soTimeout`, `2s` `logcat -t 120` timeout in `ReportExporter`, immediate `"Saving xxmi_report.txt..."` UI feedback.
  - `ShadowHook` resilience: `SHADOWHOOK_MODE_SHARED`, `dlsym` + `shadowhook_hook_func_addr` with `shadowhook_hook_sym_name` fallback, `hooks_ok = (stub_i != nullptr)`, plus `sh_init_errno`, `sh_gipa_errno`, `sh_gdpa_errno`, `sh_err_msg` in JSON + UI.
- **Next Milestone (Phase 1c / Phase 2)**:
  1. Re-test `dev-0.1.1` `app-debug.apk` on Adreno 650 and inspect `xxmi_report.txt`.
  2. Integrate `NewBlackbox`-based `:game` container host and Vulkan draw/dispatch bytecode VM (`vkCmdDrawIndexed` / `vkCmdDispatch`).
