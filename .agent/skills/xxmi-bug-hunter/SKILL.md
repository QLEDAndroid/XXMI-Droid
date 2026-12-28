---
name: xxmi-bug-hunter
description: Systematic root-cause bug hunter for Python-to-C++20 .xxmivk ABI issues, Android 14-16 container failures, 16 KB page alignment, BC6H/ASTC HDR fallbacks, and Vulkan validation errors.
---
# XXMI-Droid Bug Hunter

## Triage Checklist (Check in Order)

1. **Python ↔ C++20 ABI Drift**:
   - Run `python3 -m unittest discover -s tests -v`.
   - Verify struct sizes (`64B` header, `48B` asset, `24B` var, `40B` rule, `8B` inst) and 16-byte `data_offset` alignment.
2. **Android 14–16 Container Crashes**:
   - `SecurityException: Writable dex file` → ensure APK/split APKs are mounted read-only directly from `sourceDir`/`splitSourceDirs`.
   - `dlopen failed: ... is not 16 KB aligned` → check `-Wl,-z,max-page-size=16384` in CMake/NDK flags.
   - Missing `.so` with `extractNativeLibs="false"` → add `<split_arm64_apk>!/lib/arm64-v8a` to native library search paths.
3. **Vulkan Hook / Rendering Bugs**:
   - Hook never fires → confirm `init_vulkan_preinit_hooks()` ran in `attachBaseContext()` before `libunity.so` loaded.
   - Skinned mesh explodes or stays invisible → verify `vkCmdDispatch` (`DRAW_TYPE == 1`) and `RESIZE_BUFFER` (`VertexLimitRaise`) updated the compute-skinning storage buffer.
   - Black/pink HDR textures (`Halo`/`Wings`) → check if GPU lacks `VK_EXT_texture_compression_astc_hdr`; re-transcode with `--tex-mode rgba8` or `--no-astc-hdr`.
4. **Mod `.ini` Edge Cases**:
   - Dangling `[Resource...]` refs (like `ResourceRobinFaceTexcoord` in `Robin.ini`) must warn and skip, never crash.
   - Mixed `Resource\ZZMI\*` + raw `ps-tN` lines must both emit valid bytecode opcodes.
