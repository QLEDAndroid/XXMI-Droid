"""Deterministic 3-way CAB / .resS multi-mod stacker and conflict reporter."""
from __future__ import annotations

import json
from dataclasses import asdict, dataclass, field
from typing import Any


def _align_up(val: int, alignment: int) -> int:
    if alignment <= 1:
        return val
    return (val + alignment - 1) & ~(alignment - 1)


def _norm_hash(h: str) -> str:
    s = h.strip().lower()
    if s.startswith("0x"):
        s = s[2:]
    return s


@dataclass(frozen=True)
class CabAssetEntry:
    asset_hash: str
    slot: str
    ress_offset: int
    ress_size: int
    bundle_id: str = ""


@dataclass(frozen=True)
class ModStackEntry:
    mod_id: str
    display_name: str
    priority: int
    assets: list[CabAssetEntry] = field(default_factory=list)
    character_slots: list[str] = field(default_factory=list)


@dataclass(frozen=True)
class SlotConflict:
    conflict_type: str  # "ASSET_HASH_OVERLAP" | "CHARACTER_SLOT_OVERLAP"
    key: str
    mod_ids: list[str]
    mod_names: list[str]
    message: str


@dataclass(frozen=True)
class ResolvedRessPlacement:
    mod_id: str
    asset_hash: str
    slot: str
    offset: int
    size: int
    replaces_stock: bool


@dataclass
class CabMergePlan:
    ok: bool
    stock_ress_end: int
    merged_ress_size: int
    placements: list[ResolvedRessPlacement] = field(default_factory=list)
    conflicts: list[SlotConflict] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)

    def to_dict(self) -> dict[str, Any]:
        return {
            "ok": self.ok,
            "stock_ress_end": self.stock_ress_end,
            "merged_ress_size": self.merged_ress_size,
            "placements": [asdict(p) for p in self.placements],
            "conflicts": [asdict(c) for c in self.conflicts],
            "warnings": list(self.warnings),
        }

    def to_json(self) -> str:
        return json.dumps(self.to_dict(), indent=2)


def plan_three_way_cab_merge(
    stock_base: list[CabAssetEntry],
    mods: list[ModStackEntry],
    alignment: int = 16,
) -> CabMergePlan:
    """Plan a deterministic 3-way merge (stock base + Mod A + Mod B + ...) with conflict detection."""
    stock_by_hash: dict[str, CabAssetEntry] = {}
    stock_ress_end = 0
    for entry in stock_base:
        nh = _norm_hash(entry.asset_hash)
        stock_by_hash[nh] = entry
        end = entry.ress_offset + entry.ress_size
        if end > stock_ress_end:
            stock_ress_end = end

    cursor = _align_up(stock_ress_end, alignment)
    ordered_mods = sorted(mods, key=lambda m: (m.priority, m.mod_id))

    claimed_hashes: dict[str, ModStackEntry] = {}
    claimed_slots: dict[str, ModStackEntry] = {}
    placements: list[ResolvedRessPlacement] = []
    conflicts: list[SlotConflict] = []
    warnings: list[str] = []
    seen_conflict_keys: set[tuple[str, str]] = set()

    for mod in ordered_mods:
        # Check explicit character-slot claims on the mod
        mod_slots = {s.strip() for s in mod.character_slots if s.strip()}
        for a in mod.assets:
            if a.slot.strip():
                mod_slots.add(a.slot.strip())

        for slot in sorted(mod_slots):
            prev = claimed_slots.get(slot)
            if prev is not None and prev.mod_id != mod.mod_id:
                ck = ("CHARACTER_SLOT_OVERLAP", f"{slot}:{prev.mod_id}:{mod.mod_id}")
                if ck not in seen_conflict_keys:
                    seen_conflict_keys.add(ck)
                    conflicts.append(
                        SlotConflict(
                            conflict_type="CHARACTER_SLOT_OVERLAP",
                            key=slot,
                            mod_ids=[prev.mod_id, mod.mod_id],
                            mod_names=[prev.display_name, mod.display_name],
                            message=f"Both '{prev.display_name}' and '{mod.display_name}' target slot '{slot}'.",
                        )
                    )
            elif prev is None:
                claimed_slots[slot] = mod

        for asset in sorted(mod.assets, key=lambda x: (_norm_hash(x.asset_hash), x.slot)):
            nh = _norm_hash(asset.asset_hash)
            prev_mod = claimed_hashes.get(nh)
            if prev_mod is not None and prev_mod.mod_id != mod.mod_id:
                ck = ("ASSET_HASH_OVERLAP", f"{nh}:{prev_mod.mod_id}:{mod.mod_id}")
                if ck not in seen_conflict_keys:
                    seen_conflict_keys.add(ck)
                    conflicts.append(
                        SlotConflict(
                            conflict_type="ASSET_HASH_OVERLAP",
                            key=nh,
                            mod_ids=[prev_mod.mod_id, mod.mod_id],
                            mod_names=[prev_mod.display_name, mod.display_name],
                            message=f"Asset hash {nh} is claimed by both '{prev_mod.display_name}' and '{mod.display_name}'.",
                        )
                    )
                continue

            claimed_hashes[nh] = mod
            replaces_stock = nh in stock_by_hash
            if not replaces_stock:
                warnings.append(f"Mod '{mod.display_name}' adds unmapped hash {nh} (not in stock base).")

            offset = _align_up(cursor, alignment)
            placements.append(
                ResolvedRessPlacement(
                    mod_id=mod.mod_id,
                    asset_hash=nh,
                    slot=asset.slot,
                    offset=offset,
                    size=asset.ress_size,
                    replaces_stock=replaces_stock,
                )
            )
            cursor = offset + asset.ress_size

    return CabMergePlan(
        ok=(len(conflicts) == 0),
        stock_ress_end=stock_ress_end,
        merged_ress_size=_align_up(cursor, alignment),
        placements=placements,
        conflicts=conflicts,
        warnings=warnings,
    )
