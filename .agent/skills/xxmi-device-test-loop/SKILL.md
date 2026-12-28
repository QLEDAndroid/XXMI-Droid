---
name: xxmi-device-test-loop
description: Non-root two-tab Windows PowerShell, ADB, screen capture, layer-by-layer log analysis, low-token diagnostic zip packaging, and GitHub Actions CI loop for XXMI-Droid.
---
# XXMI-Droid Non-Root Device Test Loop

## Workflow

1. **Offload Heavy Builds to GitHub Actions**:
   - Edit code locally, run `python3 -m unittest discover -s tests -v`, commit, and push.
   - Trigger/monitor CI via `gh workflow run` / `gh run list`, then pull artifacts via `gh run download <run_id> -D _artifact`.
2. **Two-Tab PowerShell + ADB Setup (Zero Root)**:
   - **Tab A (Control)**: Push `.xxmivk` bundles to `/sdcard/XXMI-Droid/Mods/`, install host container APK (`adb install -r`), launch test target, and run `scripts/pack_low_token_diag.ps1`.
   - **Tab B (Monitor)**: Clear buffer (`adb logcat -c`) before each run, then stream filtered tags:
     `adb logcat -v time XXMI_VK:V ShadowHook:V AndroidRuntime:E *:S`
3. **Binary-Safe Screen Capture on Windows**:
   - Always wrap `screencap` in `cmd /c` so PowerShell does not corrupt PNG bytes:
     `cmd /c "adb exec-out screencap -p > _screen.png"`
   - For short motion/render clips, cap bitrate and duration:
     `adb shell screenrecord --bit-rate 1500000 --size 720x1600 --time-limit 12 /sdcard/Download/clip.mp4`
4. **Analyze Layer by Layer (Never Dump Full Logs)**:
   - Layer 1: Container mount (`sourceDir` + `splitSourceDirs`, read-only DCL, 16 KB page `dlopen`).
   - Layer 2: Pre-init Vulkan hook (`vkGetInstanceProcAddr` + `vkGetDeviceProcAddr` attached before `libunity.so`).
   - Layer 3: `.xxmivk` `mmap` load (magic `XMVK`, checksum, `RuleEntry` count).
   - Layer 4: Draw/Dispatch override (`vkCmdDispatch` for `DRAW_TYPE == 1`, `vkCmdDrawIndexed` for `DRAW_TYPE == 2 | 4`).
5. **Pack Low-Token Diagnostic Zip**:
   - Run `scripts/pack_low_token_diag.ps1` (outputs `< 5 MB` zip with `meta.txt`, filtered `summary.txt`, 120-line head / 200-line tail logs, and screenshots) and auto-clean staging folders.

## Gotchas

- Never use `su` or `/data/local/tmp` root scripts—this project is strictly non-root.
- Normalize any pushed `.sh` scripts to LF (`\n`) with UTF-8 no-BOM (`[Text.UTF8Encoding]::new($false)`).
- Always resolve paths with `(Resolve-Path ...).Path` before calling `.NET` `[IO.File]` APIs in PowerShell.
