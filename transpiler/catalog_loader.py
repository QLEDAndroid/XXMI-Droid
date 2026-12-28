"""Hash-to-asset catalog loader for XXMI-Droid (.tsv catalog + JSON skeleton fallback)."""
from __future__ import annotations

import json
from dataclasses import dataclass, asdict
from pathlib import Path
from typing import Any


@dataclass(frozen=True)
class CatalogEntry:
    hash_hex: str
    hash_int: int
    asset_path: str
    bundle_id: str
    asset_type: str
    character_slot: str
    source: str = "tsv"

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


def _normalize_hash(raw: str) -> tuple[str, int] | None:
    s = raw.strip().lower()
    if s.startswith("0x"):
        s = s[2:]
    if not s:
        return None
    try:
        val = int(s, 16)
    except ValueError:
        return None
    return f"{val:08x}", val


class CatalogIndex:
    """Fast O(1) in-memory hash -> CatalogEntry lookup with JSON fallback."""

    def __init__(self) -> None:
        self._by_int: dict[int, CatalogEntry] = {}

    def __len__(self) -> int:
        return len(self._by_int)

    def add(self, entry: CatalogEntry, overwrite: bool = True) -> None:
        if overwrite or entry.hash_int not in self._by_int:
            self._by_int[entry.hash_int] = entry

    def lookup(self, hash_val: int | str) -> CatalogEntry | None:
        if isinstance(hash_val, int):
            return self._by_int.get(hash_val)
        norm = _normalize_hash(hash_val)
        if norm is None:
            return None
        return self._by_int.get(norm[1])

    def load_tsv(self, tsv_path: Path, overwrite: bool = True) -> int:
        count = 0
        text = tsv_path.read_text(encoding="utf-8", errors="replace")
        for raw_line in text.splitlines():
            line = raw_line.strip()
            if not line or line.startswith("#"):
                continue
            parts = [p.strip() for p in raw_line.rstrip("\r\n").split("\t")]
            if not parts:
                continue
            # Skip header row if present
            if parts[0].lower() in ("hash", "pc_hash", "hash_hex"):
                continue
            norm = _normalize_hash(parts[0])
            if norm is None:
                continue
            hash_hex, hash_int = norm
            asset_path = parts[1] if len(parts) > 1 else ""
            bundle_id = parts[2] if len(parts) > 2 else ""
            asset_type = parts[3] if len(parts) > 3 else ""
            character_slot = parts[4] if len(parts) > 4 else ""
            self.add(
                CatalogEntry(
                    hash_hex=hash_hex,
                    hash_int=hash_int,
                    asset_path=asset_path,
                    bundle_id=bundle_id,
                    asset_type=asset_type,
                    character_slot=character_slot,
                    source="tsv",
                ),
                overwrite=overwrite,
            )
            count += 1
        return count

    def load_json_skeleton(self, json_path: Path, overwrite: bool = False) -> int:
        data = json.loads(json_path.read_text(encoding="utf-8"))
        buffers = data.get("buffers", {})
        count = 0
        for raw_hash, info in buffers.items():
            if not isinstance(info, dict):
                continue
            norm = _normalize_hash(str(raw_hash))
            if norm is None:
                continue
            hash_hex, hash_int = norm
            label = str(info.get("label", ""))
            role = str(info.get("role", ""))
            android_hash = str(info.get("android_hash", ""))
            bundle_id = android_hash if android_hash and android_hash != "<DUMP>" else str(data.get("game_id", "zzmi"))
            self.add(
                CatalogEntry(
                    hash_hex=hash_hex,
                    hash_int=hash_int,
                    asset_path=label,
                    bundle_id=bundle_id,
                    asset_type=role,
                    character_slot=label,
                    source="json_skeleton",
                ),
                overwrite=overwrite,
            )
            count += 1
        return count


def load_catalog(
    catalog_path: Path | None = None,
    fallback_json_path: Path | None = None,
) -> CatalogIndex:
    """Load a TSV or JSON catalog, optionally merging a fallback skeleton JSON."""
    idx = CatalogIndex()
    if catalog_path is not None and catalog_path.is_file():
        if catalog_path.suffix.lower() == ".json":
            idx.load_json_skeleton(catalog_path, overwrite=True)
        else:
            idx.load_tsv(catalog_path, overwrite=True)
    if fallback_json_path is not None and fallback_json_path.is_file():
        idx.load_json_skeleton(fallback_json_path, overwrite=False)
    return idx
