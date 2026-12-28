# Session State (Compact Handoff)

- **Architecture**: XXMI-Droid Hybrid Option 1 (Zero Root, Zero Modified APKs, Zero Android VMs).
- **Verified Working**:
  - Phase 1 + 2A hardware verification on Xiaomi Pad 6 (`pipa`, Android 14, Adreno 650) PASSED (`gipa_hits=10`, `gdpa_hits=2`, `hooks_ok=true`, real PC mod `N25 Miku - Robin` converted on-device: 43 assets, 27 rules, 2 `$vars`).
  - Phase 2B (`dev-0.2.1`):
    - Fixed `\/` JSON unescaping in `xxmivk_runtime.cpp` (`active_manifest.json` paths like `mods\/...\/bundle.xxmivk` mmap cleanly).
    - Implemented `XxmiRuntime::evaluate_draw(...)` 8-byte bytecode VM (`CMP_VAR_EQ`, `CMP_DRAW_TYPE`, `JMP_IF_FALSE`, `JMP`, `SET_VAR`, `BIND_VB`, `BIND_IB`, `BIND_RAW_TEX`, `STAGE_SEM_TEX`, `APPLY_SEM_TEX`, `SKIP_DRAW`) + atomic `draws_seen`/`draws_matched`/`draws_skipped`/`dispatches_seen` counters.
    - Intercepted and forwarded all 9 Vulkan device dispatch hooks (`vkCreateBuffer`, `vkDestroyBuffer`, `vkCreateImage`, `vkDestroyImage`, `vkCmdBindVertexBuffers`, `vkCmdBindIndexBuffer`, `vkCmdBindDescriptorSets`, `vkCmdDrawIndexed`, `vkCmdDispatch`) in `vk_hook_bootstrap.cpp` and queried them in `nativeRunVulkanProbe()`.
    - Verified via `python3 -m unittest discover -s tests -v`.
- **Next Milestone (Phase 3)**:
  1. Re-test `dev-0.2.1` (`versionCode=4`, `0.2.1-dev`) on Xiaomi Pad 6: verify `N25 Miku - Robin` mmaps (`bundles=1, rules=27, vars=2`), Look & Options populates live `$var` sliders, and all 9 device hooks register via `gdpa`.
  2. Integrate `NewBlackbox`-based `:game` container host and live Vulkan buffer/image replacement in `vkCmdDrawIndexed`.
