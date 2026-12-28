# Product Requirements Document (PRD) — XXMI-Droid (Hybrid Option 1)

## 1. Objective

Enable native-speed cosmetic model, texture, and shader modding for **Zenless Zone Zero (ZZMI)** and other XXMI-supported ARPGs on stock Android 14–16 devices by splitting heavy asset conversion onto a **PC/CLI transpiler** and keeping the **Android runtime** minimal, fast, and zero-transcode.

## 2. Hard Constraints

1. **No Root**: Stock, locked-bootloader Android 14–16 devices only (no Magisk, KernelSU, or Zygisk).
2. **No Modified / Re-Signed APKs**: Mount unmodified installed APKs read-only (`ApplicationInfo.sourceDir` + `splitSourceDirs`).
3. **No Android Virtual Machines**: No guest Android OS images (e.g., Virtual Master, F1 VM, Twoyi).
4. **Native Mobile Performance**: Preserve near-native ARM64 frame rates, thermals, and ~25–30 GB mobile storage, supporting both **Adreno** and **Mali/Dimensity** GPUs.

## 3. Core Subsystems

1. **PC/CLI Mod Transpiler (`transpiler/xxmi_transpile.py` + `texture_transcoder.py`)**:
   - Parses real ZZMI `.ini` files (supporting both modern `CommandList\ZZMI\SetTextures` + `DRAW_TYPE` + `VertexLimitRaise` and legacy `this = Resource...` / `ps-tN` slots).
   - Automatically prunes unreferenced files on disk and handles dangling resource references safely.
   - Transcodes BC7 (`DXGI 99/98`), BC6H HDR (`DXGI 95`), and `.jpg`/`.png` into **ASTC 4x4/6x6** (`astcenc`) or zero-dependency **RGBA8** (`Pillow`), emitting a single 16-byte-aligned `.xxmivk` binary bundle.
2. **Frame Dumper & Hash Mapper (`xxmi-match`)**:
   - Single-frame Vulkan capture inside `libxxmi_vk.so` (triggered via `@xxmi_droid_ipc`), matched geometrically (normalized vertex cloud Chamfer distance) and perceptually (dHash + SSIM) against PC ZZMI `F8` dumps to auto-generate `hash_map.json`.
3. **Lightweight Android 14–16 Userspace Container & Vulkan Hook (`native/`)**:
   - Thin 2-process container shell (modeled on `NewBlackbox` / Android 14–16 read-only APK mounting + 16 KB page alignment).
   - Pre-init 2-symbol `ShadowHook` on `libvulkan.so` (`vkGetInstanceProcAddr` / `vkGetDeviceProcAddr`), intercepting both `vkCmdDrawIndexed` and `vkCmdDispatch` (Unity compute skinning).
   - Zero-copy `mmap` loader for `.xxmivk` bundles with an 8-byte fixed-width rule VM and Unix-socket IPC for touch-overlay `$var` toggles.

## 4. Non-Goals

- Anti-cheat bypassing, integrity-check evasion, or APK tampering.
- Root-only Zygisk modules or full Android-in-Android virtual machines.
- On-device BC7/BC6H-to-ASTC transcoding or on-device HLSL compilation.
