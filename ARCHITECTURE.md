# Architecture Specification — XXMI-Droid (Hybrid Option 1)

## 1. End-to-End Pipeline

```mermaid
flowchart LR
    PC_MOD["PC ZZMI Mod Folder (.ini, .buf, .ib, .dds, .jpg)"]
    HMAP["hash_map.json (PC DX11 -> Android Vulkan)"]
    TRANS["xxmi-transpile + texture_transcoder (PC/CLI)"]
    BUNDLE[".xxmivk Binary Bundle (16B-aligned, mmap-ready)"]
    HOST["Android 14-16 Userspace Container (:game process)"]
    HOOK["libxxmi_vk.so (ShadowHook: GIPA + GDPA)"]
    VK["Android libvulkan.so (Adreno / Mali GPU)"]

    PC_MOD --> TRANS
    HMAP --> TRANS
    TRANS --> BUNDLE
    BUNDLE -->|"mmap(PROT_READ)"| HOOK
    HOST -->|"attachBaseContext -> pre-init"| HOOK
    HOOK -->|"vkCmdDispatch + vkCmdDrawIndexed"| VK
```

## 2. Binary `.xxmivk` ABI (Verified Python ↔ C++20 Parity)

| Structure | Size | Alignment | Purpose |
| :--- | :--- | :--- | :--- |
| `XxmiVkHeader` | `64 B` | 8 B | Magic `XMVK`, version, `game_id_hash`, BLAKE2b-64 payload checksum, table counts/offsets |
| `AssetEntry` | `48 B` | 8 B | `asset_id`, `AssetType`, `mip_levels`, `VkFormat`, stride/dims, 16B-aligned `data_offset` |
| `VarEntry` | `24 B` | 8 B | `$variable` initial/min/max/step values and touch-overlay visibility flags |
| `RuleEntry` | `40 B` | 8 B | Sorted ascending by `match_hash` for $O(\log n)$ `std::lower_bound` lookup + draw context |
| `Instruction` | `8 B` | 4 B | Fixed-width bytecode (`SKIP_DRAW`, `CMP_DRAW_TYPE`, `BIND_VB`, `BIND_IB`, `STAGE_SEM_TEX`, `APPLY_SEM_TEX`, `BIND_RAW_TEX`, `RESIZE_BUFFER`, `DRAW_INDEXED`, `DRAW_OR_DISPATCH`) |

## 3. Pre-Init Vulkan Hook & Unity Compute Skinning

1. `HostApplication.attachBaseContext()` loads `libxxmi_vk.so` before any guest DEX or `libunity.so` maps.
2. `init_vulkan_preinit_hooks()` calls `dlopen("libvulkan.so", RTLD_NOW | RTLD_GLOBAL)` and installs **two** `ShadowHook` inline hooks: `vkGetInstanceProcAddr` and `vkGetDeviceProcAddr`.
3. Per-`VkDevice` dispatch tables wrap resource creation/uploads (`vkCreateBuffer`, `vkCreateImage`, `vkUnmapMemory`, `vkCmdCopyBuffer`, `vkCmdCopyBufferToImage`), descriptor updates (`vkUpdateDescriptorSets`), compute skinning (`vkCmdDispatch` for `DRAW_TYPE == 1` + `VertexLimitRaise`), and indexed draws (`vkCmdDrawIndexed` for `DRAW_TYPE == 2 | 4`).
4. All native `.so` binaries link with `-Wl,-z,max-page-size=16384` for Android 15–16 16 KB page compatibility.
