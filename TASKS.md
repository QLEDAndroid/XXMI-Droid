# Engineering Roadmap — XXMI-Droid (Hybrid Option 1)

## Phase 0: Verified Core & ABI Parity (Complete in Starter)
- [x] Lock Hybrid Option 1 architecture (PC/CLI transpiler + zero-root Android 14–16 userspace container + 2-symbol Vulkan hook)
- [x] Prove Python → C++20 `mmap` ABI parity (`64B` header, `48B` asset, `24B` var, `40B` rule, `8B` instruction)
- [x] Build & verify `transpiler/texture_transcoder.py` on real BC7 (`99`/`98`), BC6H (`95`), and `.jpg` textures
- [x] Verify `transpiler/xxmi_transpile.py` against real ZZMI mod patterns (`N25 Miku - Robin`)
- [x] Set up GitHub Actions CI running both Python unit tests and C++20 `-Werror` ABI tests

## Phase 1: Native ARM64 Vulkan Hook on Owned Unity Test APK
- [ ] Configure Android NDK CMake build (`arm64-v8a`, `-Wl,-z,max-page-size=16384`, `ShadowHook`)
- [ ] Integrate `libxxmi_vk.so` into a minimal `NewBlackbox`-based `:game` container shell (read-only `sourceDir` + `splitSourceDirs`)
- [ ] Verify `vkGetInstanceProcAddr` + `vkGetDeviceProcAddr` capture on an owned minimal Unity Vulkan APK
- [ ] Prove 1 diffuse texture swap (`vkCmdBindDescriptorSets`) and 1 vertex buffer swap (`vkCmdBindVertexBuffers`) from a `.xxmivk` bundle

## Phase 2: In-Hook Vulkan Frame Dumper & `xxmi-match`
- [ ] Implement `CMD_CAPTURE_NEXT_FRAME` single-frame readback (`frame_trace.jsonl`, `buffers/`, `textures/`, `shaders/`)
- [ ] Build `transpiler/xxmi_match.py` (normalized vertex-cloud Chamfer matcher + dHash/SSIM texture matcher)
- [ ] Auto-populate `config/hash_maps/zzmi_robin_skeleton.json` from a real Android Agent-screen capture

## Phase 3: ZZZ Vertical Slice & Touch Overlay
- [ ] Validate `vkCmdDispatch` compute-skinning interception (`DRAW_TYPE == 1`) and `RESIZE_BUFFER` (`VertexLimitRaise`)
- [ ] Add Android floating touch overlay over `@xxmi_droid_ipc` Unix socket for live `$var` toggles and `.xxmivk` reloads
- [ ] Benchmark frame time (< 5% overhead) on Adreno and Mali/Dimensity test devices
