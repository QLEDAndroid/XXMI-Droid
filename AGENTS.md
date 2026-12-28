# AGENTS.md — Antigravity Engineering Rules (XXMI-Droid Hybrid)

## 1. Hard Architectural Invariants (DO NOT VIOLATE)

- **NO ROOT**: Never add `su`, Magisk, KernelSU, or Zygisk dependencies.
- **NO MODIFIED APKs**: Never patch manifests, inject DEX/SO into APKs, or re-sign commercial game APKs.
- **NO ANDROID VMs**: Never pivot to Virtual Master, F1 VM, Twoyi, or guest Android OS images.
- **NO ANTI-CHEAT BYPASSES**: Keep all work strictly focused on clean-room Vulkan graphics interception, binary asset transpilation, and standard userspace container lifecycle.
- **STRICT PYTHON ↔ C++20 ABI PARITY**: Any change to `transpiler/xxmi_transpile.py` struct packing MUST update `native/include/xxmivk_format.hpp` in the same commit and pass both `unittest` and `g++ -std=c++20 -Wall -Wextra -Werror` ABI verification.

## 2. Real-World ZZMI Mod Invariants (Verified Against `N25 Miku - Robin`)

- Always support **both** semantic `Resource\ZZMI\{Diffuse,NormalMap,LightMap,MaterialMap}` + `CommandList\ZZMI\SetTextures` **and** raw `ps-tN` / `this = Resource...` texture bindings.
- Always support `DRAW_TYPE` bitmask branching (`1` = Unity compute/VS skinning → `vkCmdDispatch`, `2 | 4` = indexed render → `vkCmdDrawIndexed`) and `VertexLimitRaise` (`RESIZE_BUFFER`).
- Always handle `DXGI_FORMAT_BC7_UNORM_SRGB` (99), `DXGI_FORMAT_BC7_UNORM` (98), `DXGI_FORMAT_BC6H_UF16` (95), and `.jpg`/`.png` inputs cleanly.
- Never crash on dangling/unresolved resource references in mod `.ini` files; log a warning and skip the broken bind.

## 3. Verification Loop

1. Run `python3 -m unittest discover -s tests -v` (runs Python transpiler tests + compiles and executes `native/tests/test_xxmivk_reader.cpp` on a freshly emitted `.xxmivk` binary).
2. Keep `.github/workflows/ci-validate.yml` green on every push/PR; offload Android NDK ARM64 cross-compilation (`-Wl,-z,max-page-size=16384`) to GitHub Actions.
3. Validate `libxxmi_vk.so` + userspace container boot on an **owned minimal Unity Vulkan test APK** first before testing live-service titles.

## 4. Installed Skills & Upstream REA Integration (`.agent/skills/`)

### Project-Specific Workflow Skills
- `xxmi-device-test-loop`: Non-root ADB deploy, `cmd /c` binary-safe screencap, bounded `logcat` slicing, and low-token diagnostic zip loop.
- `xxmi-vulkan-re-analyzer`: Vulkan frame-dump inspection, vertex/index buffer layout comparison, and PC-to-Android hash matching.
- `xxmi-bug-hunter`: Root-cause defect isolation across container, ShadowHook PLT, `.xxmivk` VM, and texture transcoding boundaries.
- `xxmi-transpile-verify`: End-to-end Python transpiler + C++20 `mmap` ABI parity verification gate.

### Upstream REA (Reverse Engineer Anything) Skills (from `morluto/rea` & `smartworldarafath/REA_Skill`)
- `reverse-engineer-anything`: Official REA v64 master skill (`morluto/rea`) with lazy-loaded `references/` (`native-and-artifacts.md`, `android-applications.md`, `runtime-observation.md`, `evidence-workflows.md`).
- `rea-bug-fix`: Owning-boundary defect tracing, independent failing regression tests, and superseding cleanup (`morluto/rea`).
- `rea-analysis-optimization`: Context, latency, CPU, and memory optimization for RE analysis pipelines (`morluto/rea`).
- `rea-binary-disassembly`: Linux ELF `.so` (ARM64/x86-64) static & dynamic analysis (`smartworldarafath/REA_Skill`).
- `rea-game-asset-recovery`: Unity / HLSL / SPIR-V / GLSL shader & mesh inspection (`smartworldarafath/REA_Skill`).
- `rea-artifact-format`: Binary format probes, layout extractors, and bounded readers (`smartworldarafath/REA_Skill`).
- `rea-performance-crash-triage`: Tombstone / core dump / GPU frame crash forensics (`smartworldarafath/REA_Skill`).

### REA MCP Server & Token-Saver Discipline
- Optional MCP setup on Windows/Linux host: `npx -y rea-agents@latest setup` (see `.mcp.json` for pre-wired config).
- **Token-Saver Rule**: Never preload `reverse-engineer-anything/references/*.md` into general coding sessions; open only the single reference file needed for an active binary/ELF/Android RE task, and always use REA `detail: "summary"` first.
