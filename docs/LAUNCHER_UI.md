# XXMI-Droid Android Launcher UI & IPC Architecture (`docs/LAUNCHER_UI.md`)

Compact design spec for the non-root Android launcher (`com.xxmidroid.launcher`), scoped-storage mod layout, and `@xxmi_droid_ipc` protocol between the `:ui` process and `libxxmi_vk.so` in the `:game` container process.

## 1. Process Topology & Non-Root Boundaries

Single APK, two isolated processes under the same Android UID:

| Process | Stack | Responsibility | 
| ----- | ----- | ----- | 
| **`:ui`** (Main) | Kotlin + Jetpack Compose | Installed game discovery, SAF mod import, profile/load-order management, `hash_map.json` sync, launch trigger, diagnostics export. | 
| **`:game`** (Container) | `NewBlackbox`-based host + `libxxmi_vk.so` (`ShadowHook`) | Read-only mount of unmodified target APK (`sourceDir` + `splitSourceDirs`), pre-init Vulkan hook, `.xxmivk` `mmap` runtime, in-container toggle HUD. | 

**Hard Boundaries**:

* **Zero root / Zero APK modification / Zero VMs**: Target games are discovered read-only via `<queries>` in `AndroidManifest.xml`.

* **In-Container HUD First**: Render the live toggle overlay inside the `:game` Activity window hierarchy (`PopupWindow` / overlay `View`) so Android 14–16 users do not need `SYSTEM_ALERT_WINDOW` ("Draw over other apps") unless they explicitly opt into external overlay mode.

## 2. `:ui` Screen Map

### Phase 1 — Minimal 1-Screen Harness (Ship First)

1. **Target Selector**: Dropdown of `<queries>`-visible packages (defaulting to owned Unity Vulkan test APK).

2. **Bundle Picker**: SAF `ACTION_OPEN_DOCUMENT` button to import one `.xxmivk` file into app-private storage.

3. **Launch & Health Strip**: `Launch in Container` button + live status pill (`Idle` / `Hook Ready` / `IPC Connected` / `Error`) + last 30 lines of filtered `XXMI-VK` log.

### Phase 3 — Full Launcher Experience

1. **Games Hub**: Horizontal game selector (ZZZ, GI, HSR, WuWa, Test APK) showing detected versionCode, active profile name, enabled mod count, and primary **Play with XXMI** button.

2. **Mod Manager**: Per-game scrollable list of mod cards with enable/disable switch, drag-to-reorder priority, preview thumbnail (`thumb.webp`), asset/rule count badge, and **hash conflict warning** (highlighted when two enabled bundles claim the same `match_hash`).

3. **Hash Maps & Frame Dumps**: Active `hash_map.json` patch tag per game, import/update button, and one-tap **Export Low-Token Diagnostic Zip** (`frame_trace.jsonl` + cropped screenshot + bounded log tail).

4. **In-Game Floating HUD** (inside `:game`):

   * Collapsed state: translucent draggable edge pill.

   * Expanded drawer: live `$var` toggles/sliders populated directly from `VarEntry` (`var_id`, `min_value`, `max_value`, `step_value`), **Reload Mods**, **Capture Next Frame** (`CMD_CAPTURE_NEXT_FRAME`), and a 1-line telemetry bar (`FPS | Hook µs | Matched Draws`).

## 3. SAF Import & App-Private Storage Layout

Android 14–16 Scoped Storage restricts direct POSIX file paths on `/sdcard/`. The `:ui` process imports user-picked files through SAF (`ACTION_OPEN_DOCUMENT`) and copies them into `Context.getFilesDir()/xxmi/` so `libxxmi_vk.so` can `open()` + `mmap(PROT_READ, MAP_PRIVATE)` directly with zero storage permissions.

```
/data/user/0/com.xxmidroid.launcher/files/xxmi/
├── global_config.json                 # UI prefs, HUD position, telemetry toggle
└── games/
    └── <package_name>/                # e.g., com.HoYoverse.Nap
        ├── hash_map.json              # PC -> Android Vulkan buffer/tex hash map
        ├── active_manifest.json       # Atomically replaced (write .tmp -> rename)
        ├── mods/
        │   └── <mod_uuid>/
        │       ├── bundle.xxmivk      # 16-byte aligned binary mmap'd by libxxmi_vk.so
        │       ├── meta.json          # Display name, author, SHA-256, rule_count
        │       └── thumb.webp         # Optional 256x256 card thumbnail
        └── dumps/
            └── <YYYYMMDD_HHMMSS>/     # Single-frame readback from CMD_CAPTURE_NEXT_FRAME
                ├── frame_trace.jsonl
                ├── buffers/
                └── textures/

```

**Atomic Manifest Contract (`active_manifest.json`)**:

* `:ui` writes `active_manifest.json.tmp`, calls `fsync()`, and atomically `rename()`s over `active_manifest.json` before launching `:game` or sending `RELOAD_MANIFEST`.

* Payload schema:

```
{
  "schema_version": 1,
  "package_name": "com.HoYoverse.Nap",
  "hash_map_path": "hash_map.json",
  "enabled_bundles": [
    { "mod_id": "robin_n25", "path": "mods/robin_n25/bundle.xxmivk", "priority": 0 }
  ]
}

```

## 4. `@xxmi_droid_ipc` Socket Protocol

### Transport & Security

* **Socket**: Linux abstract-namespace Unix domain socket `AF_UNIX`, `SOCK_SEQPACKET` (message-boundary preserving; fallback `SOCK_STREAM`).

* **Address**: `\0xxmi_droid_ipc_<uid>` (where `<uid>` is `getuid()`, shared by `:ui` and `:game`).

* **Server**: `libxxmi_vk.so` spawns a dedicated `xxmi_ipc_thread` on `init_vulkan_preinit_hooks()` and binds the socket.

* **Peer Auth**: On `accept()`, `libxxmi_vk.so` calls `getsockopt(fd, SOL_SOCKET, SO_PEERCRED, ...)` and immediately closes any connection where `cred.uid != getuid()`.

### Wire Framing (12-Byte Little-Endian Header)

Every message on the socket uses a fixed 12-byte header followed by `payload_len` bytes (max 64 KiB):

```
struct alignas(4) XxmiIpcHeader {
    uint32_t magic;       // 0x494D5858 ("XXMI" little-endian)
    uint16_t version;     // 1
    uint16_t msg_type;    // See message table below
    uint32_t payload_len; // Byte length of payload following this header
};
static_assert(sizeof(XxmiIpcHeader) == 12);

```

### Message Catalog

| `msg_type` | Name | Direction | Format | Payload / Purpose | 
| ----- | ----- | ----- | ----- | ----- | 
| `0x0001` | `HELLO` | `:ui → :game` | JSON | `{"client":"ui","proto":1}` | 
| `0x0002` | `HELLO_ACK` | `:game → :ui` | JSON | `{"pid":12345,"gpu":"Adreno 750","bundles":1,"hooks_ok":true}` | 
| `0x0010` | `SET_VAR` | `:ui → :game` | **Binary (8B)** | `uint16_t bundle_idx; uint16_t var_id; float value;` — zero-alloc live `$var` toggle. | 
| `0x0011` | `GET_VARS` | `:ui → :game` | Empty (0B) | Requests current `VarEntry` table across all loaded bundles. | 
| `0x0012` | `VARS_SNAPSHOT` | `:game → :ui` | JSON | `{"vars":[{"b":0,"id":0,"name":"$swapvar","val":1.0,"min":0,"max":3,"step":1}]}` | 
| `0x0020` | `RELOAD_MANIFEST` | `:ui → :game` | Empty (0B) | Signals `libxxmi_vk.so` to re-read `active_manifest.json` and swap `mmap` table at next frame boundary. | 
| `0x0021` | `RELOAD_RESULT` | `:game → :ui` | JSON | `{"ok":true,"loaded":2,"warnings":["dangling:ResourceRobinFaceTexcoord"]}` | 
| `0x0030` | `CMD_CAPTURE_NEXT_FRAME` | `:ui → :game` | JSON | `{"include_textures":true,"include_buffers":true}` — arms 1-frame Vulkan readback. | 
| `0x0031` | `CAPTURE_DONE` | `:game → :ui` | JSON | `{"ok":true,"dump_dir":"dumps/20261228_104500","draws":412,"textures":38}` | 
| `0x0040` | `STATS_TICK` | `:game → :ui` | **Binary (24B)** | `uint32_t fps_x100, hook_us, matched_draws, swapped_tex, swapped_vb, active_bundles;` (pushed at 2 Hz when HUD open). | 
| `0x00FF` | `ERROR` | Bidirectional | JSON | `{"code":"BAD_MANIFEST","message":"checksum mismatch"}` | 

### Render-Thread Lock-Free Rule

* **Never** perform socket I/O or JSON parsing inside `xxmi_vkCmdDrawIndexed` or `xxmi_vkCmdDispatch`.

* `xxmi_ipc_thread` writes incoming `SET_VAR` floats into a fixed `std::atomic<float>` array indexed by `(bundle_idx, var_id)` and stages `RELOAD_MANIFEST` / `CMD_CAPTURE_NEXT_FRAME` into an atomic swap pointer consumed once per `vkQueuePresentKHR`.