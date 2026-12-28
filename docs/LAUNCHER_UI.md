# XXMI-Droid Android Launcher UI & Dual-Mode Architecture (`docs/LAUNCHER_UI.md`)

Design specification for the XXMI-Droid launcher (`com.xxmidroid.launcher`), Dual-Mode execution model (Shizuku Static `.blk` default + optional Root/Zygisk), plain-language UI cards, responsive tablet layout, and `@xxmi_droid_ipc` protocol.

## 1. Dual-Mode Execution & Hard Boundaries

| Mode | Privilege | Mechanism | Use Case |
| --- | --- | --- | --- |
| **Shizuku Static `.blk` (Default)** | Non-root (Shizuku UID 2000) | Patches `2837526243.blk` + `4294967281.blk` cleanly with `StockBlkGuard` backup & recovery | Non-root Android 11–16 devices (e.g., Xiaomi Pad 6) |
| **Zygisk Hook (Optional)** | Root (Magisk / KernelSU / APatch) | `libxxmi_zygisk.so` injects `libxxmi_vk.so` (`ShadowHook`) directly into the host game process | Rooted devices wanting live `$var` HUD toggles |
| **Vulkan Test Probe** | App UID (`:game` process) | `GameContainerActivity` + `libxxmi_vk.so` | Owned minimal Unity Vulkan test APK validation |

**Hard Boundaries**:
- **Zero modified APKs / Zero Android VMs**: Target games are discovered read-only via `<queries>` in `AndroidManifest.xml`.
- **No embedded decryption keys**: `Mhy1KeyExtractor` extracts `mhy1` keys cleanly from the user's installed `libunity.so` at runtime (or via user-imported `mhy1_keys.json`).

## 2. Launcher Screen Map & Responsive Tablet Layout

1. **Persistent Top Bar**:
   - Visual game switcher tiles (`ZZZ`, `GI`, `HSR`, `WuWa`, `Test`) with live active mod count badges
   - `+` (`Import Mod` via SAF `.zip` or `.xxmivk`) and primary **`Play`** CTA (runs `PreLaunchInspector` health, stock-guard, Shizuku, and slot-conflict checks before launch)
2. **Game Status & Guided Action Card**:
   - Color-coded status pill: **Ready** (Green), **Action Needed** (Amber), **Needs Repair** (Red).
   - Plain-language status copy: `Original Game Files Safe`, `Mods Active`, `Game Updated — Tap to Repair`, `New Game Update Detected`, `Connecting to Shizuku...`.
   - 1-tap guided primary action button when needed (`Connect Shizuku`, `Restore Original Files`, `Update Backup for New Version`).
3. **Segmented Tab Bar (`Mods` | `Health`)**:
   - Full width on phones; constrained to a compact `360.dp` segmented pill on tablets (`screenWidthDp >= 600`, e.g., Xiaomi Pad 6 landscape).
4. **Mods Tab (Responsive 1-Col Phone / 2-Col Tablet Grid)**:
   - **Loadouts Chip Bar**: 1-tap switching between `Clean Stock (All Off)` and user-saved loadouts (`loadouts.json`), plus `+ Save`, rename, and delete.
   - **Search & Character/Slot Filter Chips**: Live search bar + `All`, `Active`, and auto-derived character/slot tags.
   - **First-Time Onboarding**: 3-step interactive onboarding card when 0 mods are imported (`Connect Shizuku` → `Import Your First Mod` → `Pick Preset & Play`).
   - Uses `LazyVerticalGrid(GridCells.Fixed(2))` when `screenWidthDp >= 600`, `1` column on narrow phones.
   - Interactive mod cards with tappable thumbnail slot (saves custom image as `thumb.webp`), human-readable size (`MB` when `>= 1024 KB`, else `KB`), clickable status subtitle, enable `Switch`, scrollable static preset/variant chips (from `presets.json` / `meta.json`), snackbar feedback, and **slot-conflict warnings** when two enabled mods target the same character slot.
5. **Health Tab & Expandable Advanced Diagnostics Drawer**:
   - **Mod Setup & Connection**: Shizuku status, game key readiness, **`Low-Memory Mode (Recommended for 4–6 GB RAM)`** toggle, and **OTA Asset Catalog** (`CatalogUpdater` status, update badge, and `Check Catalog Update` button).
   - **Game Files Safety & Backup**: Plain-language stock guard status + 1-tap `Restore Original Files`.
   - **Diagnostics & Reports**: `Run Health Check` (`BlockEngineDiagnostic` using `BuildConfig.VERSION_NAME`), `Export Diagnostic Report`, `Save Hook Report`.
   - **Advanced / Technical Details (Expandable Accordion)**: Collapsed by default; exposes package name, Shizuku UID, SHA-256 hashes, `res_version_persist`, `.blk` paths, `Extract Keys`, `Import Keys JSON`, `Open Vulkan Test Probe`, diagnostic JSON, and bounded activity logs.

## 3. App-Private Storage Layout

```
/data/user/0/com.xxmidroid.launcher/files/xxmi/
└── games/
    └── <package_name>/                # e.g., com.HoYoverse.Nap
        ├── active_manifest.json       # Atomically written (tmp -> fsync -> rename)
        ├── loadouts.json              # Per-game saved Mod Loadouts
        ├── catalog.tsv                # OTA-updated zzz_catalog.tsv (atomic swap)
        ├── catalog_meta.json          # Catalog entry count, SHA-256, updated_at_ms
        ├── stock_2837526243.blk       # Clean stock backup managed by StockBlkGuard
        ├── guard_state.json           # Stock SHA-256 + res_version_persist snapshot
        ├── mhy1_keys.json             # Extracted or user-imported mhy1 key tables
        └── mods/
            └── <mod_id>/
                ├── bundle.xxmivk      # 16-byte aligned binary mmap'd by libxxmi_vk.so
                ├── meta.json          # Display name, SHA-256, selected_variant, target_bundle_tags
                ├── presets.json       # Optional compiled static [Key*] preset manifest
                ├── thumb.webp         # Optional user-picked custom thumbnail (384px WebP)
                └── preview.*          # Optional bundled card preview thumbnail
```

## 4. `@xxmi_droid_ipc` Socket Protocol (Zygisk / Test Probe)

- **Socket**: Abstract-namespace Unix domain socket `\0xxmi_droid_ipc_<uid>` (`AF_UNIX`, `SOCK_SEQPACKET`, `SO_PEERCRED` UID check).
- **Wire Framing (12B `XxmiIpcHeader`)**: `uint32_t magic (0x494D5858); uint16_t version (1); uint16_t msg_type; uint32_t payload_len;`
- **Messages**: `HELLO (0x0001)`, `HELLO_ACK (0x0002)`, `SET_VAR (0x0010, 8B binary)`, `GET_VARS (0x0011)`, `VARS_SNAPSHOT (0x0012)`, `RELOAD_MANIFEST (0x0020)`, `RELOAD_RESULT (0x0021)`, `CMD_CAPTURE_NEXT_FRAME (0x0030)`, `CAPTURE_DONE (0x0031)`, `STATS_TICK (0x0040, 24B binary)`, `ERROR (0x00FF)`.
- **Render-Thread Lock-Free Rule**: No socket I/O or JSON parsing inside `vkCmdDrawIndexed` / `vkCmdDispatch`.