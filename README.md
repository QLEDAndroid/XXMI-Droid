# XXMI-Droid (Hybrid Option 1)

Non-root Android Vulkan cosmetic model/texture modding framework for **Zenless Zone Zero (ZZMI)** and XXMI-supported ARPGs—built with a **PC/CLI transpiler (`xxmi-transpile`)** and a **lightweight native ARM64 Vulkan hook (`libxxmi_vk.so`)** inside a userspace Android container.

## Architecture Summary

- **Zero root** — runs on stock Android 14–16 devices.
- **Zero modified/re-signed APKs** — mounts the unmodified installed APK read-only in a userspace container shell.
- **Zero Android VMs** — runs native ARM64 Vulkan at near-native mobile performance and storage.
- **Pre-cooked `.xxmivk` bundles** — PC/CLI converts `.ini`, `.buf`, `.ib`, `.dds` (BC7/BC6H), and `.jpg` once into a 16-byte-aligned, zero-copy `mmap` binary container with an 8-byte fixed-width rule VM.

## Repository Layout

| Path | Purpose |
| :--- | :--- |
| `PRD.md` | Product Requirements Document, constraints, milestones, and non-goals |
| `AGENTS.md` | Antigravity / AI-agent operating rules, invariants, and test loops |
| `ARCHITECTURE.md` | Hybrid pipeline spec: `hash_map.json`, `.xxmivk` ABI, `vkCmdDispatch` + `vkCmdDrawIndexed` hooks |
| `TASKS.md` | Phased implementation roadmap |
| `native/include/xxmivk_format.hpp` | C++20 binary container ABI (`64B` header, `48B` asset, `24B` var, `40B` rule, `8B` inst) |
| `native/src/vk_hook_bootstrap.cpp` | 2-symbol pre-init ShadowHook bootstrap for `vkGetInstanceProcAddr` / `vkGetDeviceProcAddr` |
| `native/tests/test_xxmivk_reader.cpp` | C++20 `mmap` ABI parity & mini bytecode VM test |
| `transpiler/` | Python `xxmi_transpile.py` + `texture_transcoder.py` (BC7/BC6H/JPG → ASTC/RGBA8) |
| `config/hash_maps/` | `zzmi_robin_skeleton.json` real-data hash map skeleton |
| `tests/` | Automated Python + C++20 cross-ABI tests |
| `.github/workflows/ci-validate.yml` | GitHub Actions CI running Python & C++20 tests |

## Quick Verification

```bash
python3 -m unittest discover -s tests -v
```

## Antigravity Skills & Token Savers

- **`.agent/skills/`**: `xxmi-device-test-loop`, `xxmi-vulkan-re-analyzer` (REA), `xxmi-bug-hunter`, and `xxmi-transpile-verify`.
- **Token Savers**: `.antigravityignore`, `.cursorignore`, `.agent/rules/token-saver.md`, `docs/CONTEXT_MAP.md`, `docs/SESSION_STATE.md`, and `scripts/pack_low_token_diag.ps1`.
