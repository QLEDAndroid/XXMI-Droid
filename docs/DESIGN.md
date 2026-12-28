# XXMI-Droid Design System (`docs/DESIGN.md`)

Modeled directly on the real community **EMMM2** desktop mod manager (`reynalivan/emmm2`) and **XXMI-Launcher** (`spectrumqt/xxmi-launcher`), adapted cleanly for one-handed Android mobile screens.

## 1. Visual Language (EMMM2 Cobalt Dark)
- **Surfaces**: Deep Slate `#0D1017` canvas, `#131822` cards, `#1B2230` elevated controls, `#252E3F` 1dp dividers.
- **Primary Accent**: Cobalt Blue `#3B82F6` (hover `#2563EB`) for the `▶ Play` CTA, `Enabled` switches, and active tab—matching EMMM2's calm, readable aesthetic instead of harsh neon.
- **Status Pills**: Emerald `#10B981` (`Safe` / `Enabled`), Amber `#F59E0B` (`Potential` / `Heavy`), Red `#EF4444` (`Conflict` / `Errors`).

## 2. Mobile Information Architecture (4 Core Views + Persistent Top Bar)
- **Persistent Top Bar**: Game switcher dropdown (`ZZMI`, `GIMI`, `SRMI`, `Test APK`) + 1-tap **`▶ Play`** button + `+` import + Health shortcut—so launching never requires leaving the mod library.
- **Mods**: Horizontal character avatar strip (mobile adaptation of EMMM2's left object list) + 2-column visual poster cards with `Light`/`Heavy` badge and blue `Enabled`/`Disabled` switch. Tapping a card opens a bottom sheet with **Look & Options** toggles and a collapsible **Developer Details** block (hashes, rules, `$var` IDs).
- **Collections**: Named loadouts (`Stream Safe Set`, `Full Custom Set`, `Clean Vanilla`) with `SAFE`/`UNSAFE` badges and 1-tap `Apply` / `Save Current`.
- **Discover**: Community release cards (`Skins`, `UI`) with `NSFW: Hide` toggle and 1-tap `Install`.
- **Health**: EMMM2's `Need Attention` / `Errors` / `Potential` summary counters + plain-English rows (`Vulkan Loader & Container`, `Mod Script & Hash Audit`, `Heavy Mods (FPS / RAM)`, `Hash Conflicts`) where tapping **Review** reveals exact developer diagnostics (`hash_map.json`, dangling refs, ABI alignment).
