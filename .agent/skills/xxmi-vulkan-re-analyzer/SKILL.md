---
name: xxmi-vulkan-re-analyzer
description: Clean-room graphics analysis workflow (REA) for inspecting Vulkan frame dumps, SPIR-V descriptor layouts, vertex buffer strides, and generating PC-to-Android hash_map.json entries.
---
# XXMI Vulkan Graphics Analyzer (REA)

## When to Use

- Inspecting Android Vulkan `frame_trace.jsonl` captures from `libxxmi_vk.so`.
- Mapping PC ZZMI/XXMI `.ini` hashes (`vb0`, `ib`, `VertexLimitRaise`, `CommandList\ZZMI\SetTextures`) to Android Vulkan hashes and `(set, binding)` slots.

## Analysis Protocol

1. **Always Capture LOD0**: Capture both PC (`F8` ZZMI dump) and Android (`CMD_CAPTURE_NEXT_FRAME`) on the static Character/Agent Inspection screen at High character quality.
2. **Match Geometry Before Textures**:
   - Filter draws by `(indexCount, vertexCount)` and submesh `firstIndex` ratios.
   - Normalize PC (`R32G32B32_FLOAT`) and Android (`VkPipelineVertexInputStateCreateInfo` format) vertex clouds to `[0, 1]^3` and verify Chamfer distance `< 1e-3`.
   - Record exact `pc_layout` → `android_layout` stride and `VkFormat` pairs.
3. **Scope Texture Matching to Matched Draws**:
   - Compare only textures bound to already-matched geometry draw calls.
   - Decode PC `.dds` (BC7/BC6H) and Android ASTC/ETC2 `.bin` to 64×64 RGBA8 and pair via dHash + SSIM (`> 0.85`).
   - Extract `(vk_set, vk_binding, vk_array_elem)` directly from `frame_trace.jsonl` and `spirv-reflect`.
4. **Gate Confidence**: Send any match `< 0.90` to `review_queue.json` instead of silently writing uncertain hashes.
