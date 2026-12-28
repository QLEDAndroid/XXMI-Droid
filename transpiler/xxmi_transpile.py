"""ZZMI/XXMI .ini -> .xxmivk binary compiler with integrated texture transcoding."""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import struct
from pathlib import Path
from typing import Any

from transpiler.catalog_loader import CatalogIndex, load_catalog
from transpiler.ini_preset_compiler import extract_presets_from_sections
from transpiler.mesh_repacker import repack_index_buffer, repack_vertex_buffer
from transpiler.texture_transcoder import transcode_texture

XXMIVK_MAGIC   = 0x4B564D58  # "XMVK"
XXMIVK_VERSION = 1

HEADER_FMT = "<IHHQQIIIIIIIIII"   # 64 B
ASSET_FMT  = "<IBBHIIIIIIIIII"    # 48 B
VAR_FMT    = "<HHIffff"           # 24 B
RULE_FMT   = "<QBBHiiiIIII"       # 40 B
INST_FMT   = "<BBHI"              # 8 B

assert struct.calcsize(HEADER_FMT) == 64
assert struct.calcsize(ASSET_FMT)  == 48
assert struct.calcsize(VAR_FMT)    == 24
assert struct.calcsize(RULE_FMT)   == 40
assert struct.calcsize(INST_FMT)   == 8

AT_VB, AT_IB, AT_TEX_DDS, AT_TEX_IMG = 1, 2, 3, 4
MT_VB, MT_IB, MT_TEX, MT_VLIMIT = 1, 2, 3, 5

OP_NOP              = 0x00
OP_JMP_IF_FALSE     = 0x12
OP_JMP              = 0x13
OP_SET_VAR          = 0x14
OP_CMP_DRAW_TYPE    = 0x15
OP_BIND_VB          = 0x20
OP_BIND_IB          = 0x21
OP_BIND_RAW_TEX     = 0x22
OP_STAGE_SEM_TEX    = 0x24
OP_APPLY_SEM_TEX    = 0x25
OP_RESIZE_BUFFER    = 0x26
OP_CHECK_IB_OV      = 0x27
OP_SKIP_DRAW        = 0x30
OP_DRAW_INDEXED     = 0x31
OP_DRAW_OR_DISPATCH = 0x32

SEMANTIC_SLOTS = {"diffuse": 0, "normalmap": 1, "lightmap": 2, "materialmap": 3}


def hash64(data: bytes) -> int:
    return struct.unpack("<Q", hashlib.blake2b(data, digest_size=8).digest())[0]


def align16(n: int) -> int:
    return (n + 15) & ~15


def float_bits(val: float) -> int:
    return struct.unpack("<I", struct.pack("<f", val))[0]


class StringTableBuilder:
    def __init__(self) -> None:
        self.buf = bytearray(b"\x00")
        self.index: dict[str, int] = {"": 0}

    def add(self, s: str) -> int:
        if s in self.index:
            return self.index[s]
        off = len(self.buf)
        self.buf.extend(s.encode("utf-8") + b"\x00")
        self.index[s] = off
        return off


def parse_ini_sections(text: str) -> list[tuple[str, list[str]]]:
    sections: list[tuple[str, list[str]]] = []
    cur: str | None = None
    lines: list[str] = []
    for raw in text.splitlines():
        s = raw.strip()
        if not s or s.startswith(";"):
            continue
        if s.startswith("[") and s.endswith("]"):
            if cur is not None:
                sections.append((cur, lines))
            cur = s[1:-1].strip()
            lines = []
        elif cur is not None:
            lines.append(s)
    if cur is not None:
        sections.append((cur, lines))
    return sections


def compile_mod_to_xxmivk(
    ini_path: Path,
    out_path: Path,
    game_id: str = "zzmi",
    tex_mode: str = "auto",
    max_tex_dim: int = 0,
    transcode_textures: bool = True,
    catalog_path: Path | None = None,
    low_ram: bool = False,
    preset_out: Path | None = None,
    repack_meshes: bool = False,
) -> dict[str, Any]:
    mod_dir = ini_path.parent
    sections = parse_ini_sections(ini_path.read_text(encoding="utf-8", errors="replace"))
    strtab = StringTableBuilder()
    warnings: list[str] = []
    mesh_bounds: list[dict[str, Any]] = []
    catalog: CatalogIndex | None = load_catalog(catalog_path) if catalog_path is not None else None
    effective_max_dim = max_tex_dim if max_tex_dim > 0 else (1024 if low_ram else 0)

    # 1. Variables
    var_ids: dict[str, int] = {}
    var_entries: list[tuple[int, int, int, float, float, float, float]] = []
    for sec, lines in sections:
        if sec.lower() == "constants":
            for l in lines:
                m = re.match(r"^(?:global\s+)?(\$\w+)\s*=\s*([0-9.\-]+)", l, re.IGNORECASE)
                if m:
                    vn, vv = m.group(1).lower(), float(m.group(2))
                    vid = len(var_entries)
                    var_ids[vn] = vid
                    var_entries.append((vid, 0x01, strtab.add(vn), vv, 0.0, 1.0, 1.0))

    # 2. Assets
    assets_by_name: dict[str, int] = {}
    asset_records: list[dict[str, Any]] = []
    for sec, lines in sections:
        if not sec.startswith("Resource"):
            continue
        kv: dict[str, str] = {}
        for l in lines:
            if "=" in l:
                k, v = l.split("=", 1)
                kv[k.strip().lower()] = v.strip()
        fname = kv.get("filename", "")
        if not fname:
            continue
        fpath = mod_dir / fname
        if not fpath.is_file():
            warnings.append(f"Missing asset file for [{sec}]: {fname}")
            continue
        aid = len(asset_records) + 1
        ext = fpath.suffix.lower()
        res_type = kv.get("type", "").lower()

        if res_type == "buffer" or ext in (".buf", ".ib"):
            raw = fpath.read_bytes()
            if ext == ".ib" or "format" in kv:
                elem = 4 if "32" in kv.get("format", "32") else 2
                if repack_meshes:
                    ib_rep = repack_index_buffer(raw, elem_size=elem)
                    raw = ib_rep.data
                    idx_count = ib_rep.index_count
                else:
                    idx_count = len(raw) // elem
                rec = dict(asset_id=aid, type=AT_IB, mips=1, hint=0, vk_fmt=1 if elem == 4 else 0,
                           w_or_s=elem, h_or_c=idx_count, name_off=strtab.add(sec), raw=raw)
            else:
                stride = int(kv.get("stride", "0"))
                if repack_meshes and stride > 0:
                    vb_rep = repack_vertex_buffer(raw, stride=stride)
                    raw = vb_rep.data
                    v_count = vb_rep.vertex_count
                    mesh_bounds.append({
                        "resource": sec,
                        "vertex_count": v_count,
                        "stride": stride,
                        "bbox_min": list(vb_rep.bbox_min),
                        "bbox_max": list(vb_rep.bbox_max),
                    })
                else:
                    v_count = (len(raw) // stride) if stride else 0
                rec = dict(asset_id=aid, type=AT_VB, mips=1, hint=0, vk_fmt=0,
                           w_or_s=stride, h_or_c=v_count,
                           name_off=strtab.add(sec), raw=raw)
        elif transcode_textures:
            tc = transcode_texture(
                fpath,
                mode=tex_mode,
                block_size="6x6" if low_ram else "4x4",
                max_dim=effective_max_dim,
                low_ram=low_ram,
            )
            rec = dict(asset_id=aid, type=AT_TEX_DDS if ext == ".dds" else AT_TEX_IMG,
                       mips=tc.mip_levels, hint=0, vk_fmt=tc.vk_format,
                       w_or_s=tc.width, h_or_c=tc.height, name_off=strtab.add(sec), raw=tc.payload)
        else:
            raw = fpath.read_bytes()
            rec = dict(asset_id=aid, type=AT_TEX_DDS if ext == ".dds" else AT_TEX_IMG,
                       mips=1, hint=0, vk_fmt=0, w_or_s=0, h_or_c=0, name_off=strtab.add(sec), raw=raw)

        assets_by_name[sec] = aid
        asset_records.append(rec)

    # 3. Rules & Bytecode
    bytecode: list[tuple[int, int, int, int]] = []
    rule_records: list[dict[str, Any]] = []
    for sec, lines in sections:
        if not sec.startswith("TextureOverride"):
            continue
        pc_hash = 0
        m_first, m_count, m_vcount = -1, -1, -1
        ov_vcount, ov_stride = -1, -1
        target = MT_VB
        start_idx = len(bytecode)
        pending_false_jmp: int | None = None
        end_jmps: list[int] = []

        for l in lines:
            low = l.lower()
            if low.startswith("hash") and "=" in l:
                pc_hash = int(l.split("=", 1)[1].strip(), 16)
            elif low.startswith("match_first_index"):
                m_first = int(l.split("=", 1)[1].strip())
                target = MT_IB
            elif low.startswith("match_index_count"):
                m_count = int(l.split("=", 1)[1].strip())
                target = MT_IB
            elif low.startswith("override_vertex_count"):
                ov_vcount = int(l.split("=", 1)[1].strip())
                target = MT_VLIMIT
            elif low.startswith("override_byte_stride"):
                ov_stride = int(l.split("=", 1)[1].strip())
            elif low.startswith("handling") and "skip" in low:
                bytecode.append((OP_SKIP_DRAW, 0, 0, 0))
            elif low.startswith("$") and "=" in l:
                vn, vv = [x.strip() for x in l.split("=", 1)]
                bytecode.append((OP_SET_VAR, 0, var_ids.get(vn.lower(), 0), float_bits(float(vv))))
            elif low.startswith("if ") or low.startswith("elif "):
                if low.startswith("elif "):
                    end_jmps.append(len(bytecode))
                    bytecode.append((OP_JMP, 0, 0, 0))
                    if pending_false_jmp is not None:
                        delta = len(bytecode) - pending_false_jmp
                        op, fl, a0, _ = bytecode[pending_false_jmp]
                        bytecode[pending_false_jmp] = (op, fl, a0, delta)
                mask = (1 if "draw_type == 1" in low else 0) | (2 if "draw_type == 2" in low else 0) | (4 if "draw_type == 4" in low else 0)
                bytecode.append((OP_CMP_DRAW_TYPE, 0, mask, 0))
                pending_false_jmp = len(bytecode)
                bytecode.append((OP_JMP_IF_FALSE, 0, 0, 0))
            elif low == "endif":
                if pending_false_jmp is not None:
                    delta = len(bytecode) - pending_false_jmp
                    op, fl, a0, _ = bytecode[pending_false_jmp]
                    bytecode[pending_false_jmp] = (op, fl, a0, delta)
                    pending_false_jmp = None
                for j in end_jmps:
                    delta = len(bytecode) - j
                    op, fl, a0, _ = bytecode[j]
                    bytecode[j] = (op, fl, a0, delta)
                end_jmps.clear()
            elif re.match(r"^vb(\d+)\s*=", low):
                slot = int(re.match(r"^vb(\d+)", low).group(1))
                res = l.split("=", 1)[1].strip()
                if res in assets_by_name:
                    bytecode.append((OP_BIND_VB, 0, slot, assets_by_name[res]))
                else:
                    warnings.append(f"Unresolved VB in [{sec}]: {res}")
            elif low.startswith("ib") and "=" in l:
                target = MT_IB
                res = l.split("=", 1)[1].strip()
                if res in assets_by_name:
                    bytecode.append((OP_BIND_IB, 0, 1, assets_by_name[res]))
                else:
                    warnings.append(f"Unresolved IB in [{sec}]: {res}")
            elif low.startswith("checktextureoverride"):
                bytecode.append((OP_CHECK_IB_OV, 0, 0, 0))
            elif low.startswith("resource\\zzmi\\"):
                lhs, rhs = [x.strip() for x in l.split("=", 1)]
                sem_id = SEMANTIC_SLOTS[lhs.split("\\")[-1].lower()]
                res = rhs.replace("ref ", "").strip()
                if res in assets_by_name:
                    bytecode.append((OP_STAGE_SEM_TEX, 0, sem_id, assets_by_name[res]))
            elif re.match(r"^ps-t(\d+)\s*=", low):
                slot = int(re.match(r"^ps-t(\d+)", low).group(1))
                res = l.split("=", 1)[1].strip()
                if res in assets_by_name:
                    bytecode.append((OP_BIND_RAW_TEX, 0, slot, assets_by_name[res]))
            elif low.startswith("run") and "settextures" in low:
                bytecode.append((OP_APPLY_SEM_TEX, 0, 0, 0))
            elif low.startswith("drawindexed"):
                parts = [int(x.strip()) for x in l.split("=", 1)[1].split(",")]
                bytecode.append((OP_DRAW_INDEXED, 0, parts[1], parts[0]))
            elif low.startswith("draw") and "=" in l:
                parts = [int(x.strip()) for x in l.split("=", 1)[1].split(",")]
                bytecode.append((OP_DRAW_OR_DISPATCH, 0, parts[1], parts[0]))

        if ov_vcount > 0:
            bytecode.append((OP_RESIZE_BUFFER, 0, max(ov_stride, 0), ov_vcount))

        rule_records.append(dict(
            match_hash=pc_hash, target=target, priority=0,
            m_first=m_first, m_count=m_count, m_vcount=m_vcount,
            bc_start=start_idx, bc_len=len(bytecode) - start_idx,
        ))

    rule_records.sort(key=lambda r: (r["match_hash"], r["m_first"], r["m_count"]))

    asset_table_off = 64
    var_table_off   = asset_table_off + len(asset_records) * 48
    rule_table_off  = var_table_off   + len(var_entries) * 24
    bytecode_off    = rule_table_off  + len(rule_records) * 40
    strtab_off      = bytecode_off    + len(bytecode) * 8
    payload_off     = align16(strtab_off + len(strtab.buf))

    payload_blob = bytearray()
    for rec in asset_records:
        cur_pos = payload_off + len(payload_blob)
        pad = align16(cur_pos) - cur_pos
        if pad:
            payload_blob.extend(b"\x00" * pad)
        rec["data_offset"] = payload_off + len(payload_blob)
        rec["data_size"] = len(rec["raw"])
        payload_blob.extend(rec["raw"])

    body = bytearray()
    for rec in asset_records:
        body.extend(struct.pack(
            ASSET_FMT, rec["asset_id"], rec["type"], rec["mips"], rec["hint"],
            rec["vk_fmt"], rec["w_or_s"], rec["h_or_c"],
            rec["data_offset"], rec["data_size"], rec["name_off"], 0, 0, 0, 0,
        ))
    for v in var_entries:
        body.extend(struct.pack(VAR_FMT, *v))
    for r in rule_records:
        body.extend(struct.pack(
            RULE_FMT, r["match_hash"], r["target"], r["priority"], 0,
            r["m_first"], r["m_count"], r["m_vcount"], r["bc_start"], r["bc_len"], 0, 0,
        ))
    for inst in bytecode:
        body.extend(struct.pack(INST_FMT, *inst))
    body.extend(strtab.buf)
    if len(body) + 64 < payload_off:
        body.extend(b"\x00" * (payload_off - (len(body) + 64)))
    body.extend(payload_blob)

    header = struct.pack(
        HEADER_FMT,
        XXMIVK_MAGIC, XXMIVK_VERSION, 0x02,
        hash64(game_id.encode("utf-8")), hash64(bytes(body)),
        len(asset_records), len(var_entries), len(rule_records), len(bytecode),
        asset_table_off, var_table_off, rule_table_off, bytecode_off, strtab_off, payload_off,
    )
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(header + body)
    catalog_matches: list[dict[str, Any]] = []
    target_bundle_tags: list[str] = []
    if catalog is not None:
        seen_tags: set[str] = set()
        for r in rule_records:
            entry = catalog.lookup(r["match_hash"])
            if entry is not None:
                catalog_matches.append({
                    "hash": entry.hash_hex,
                    "asset_path": entry.asset_path,
                    "bundle_id": entry.bundle_id,
                    "asset_type": entry.asset_type,
                    "character_slot": entry.character_slot,
                })
                if entry.bundle_id and entry.bundle_id not in seen_tags:
                    seen_tags.add(entry.bundle_id)
                    target_bundle_tags.append(entry.bundle_id)

    preset_manifest = extract_presets_from_sections(sections, source_name=ini_path.name)
    if preset_out is not None:
        preset_out.parent.mkdir(parents=True, exist_ok=True)
        preset_out.write_text(json.dumps(preset_manifest, indent=2), encoding="utf-8")

    return {
        "output": str(out_path),
        "bytes": len(header) + len(body),
        "assets": len(asset_records),
        "vars": len(var_entries),
        "rules": len(rule_records),
        "insts": len(bytecode),
        "low_ram": low_ram,
        "max_tex_dim": effective_max_dim,
        "catalog_matches": catalog_matches,
        "target_bundle_tags": target_bundle_tags,
        "preset_count": len(preset_manifest["presets"]),
        "preset_manifest": preset_manifest,
        "repack_meshes": repack_meshes,
        "mesh_bounds": mesh_bounds,
        "warnings": warnings,
    }


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(description="Compile a PC ZZMI/XXMI mod .ini into .xxmivk.")
    p.add_argument("--ini", required=True, type=Path)
    p.add_argument("--out", required=True, type=Path)
    p.add_argument("--game-id", default="zzmi")
    p.add_argument("--tex-mode", choices=["auto", "astc", "rgba8"], default="auto")
    p.add_argument("--max-tex-dim", type=int, default=0)
    p.add_argument("--low-ram", action="store_true", help="4 GB low-RAM preset (ASTC 6x6, max_dim=1024)")
    p.add_argument("--catalog", type=Path, default=None, help="Path to TSV/JSON hash-to-asset catalog")
    p.add_argument("--preset-out", type=Path, default=None, help="Optional path to write static preset JSON manifest")
    p.add_argument("--repack-meshes", action="store_true", help="Validate strides, compute AABBs, and 16B-align VB/IB")
    args = p.parse_args(argv)
    summary = compile_mod_to_xxmivk(
        args.ini,
        args.out,
        args.game_id,
        args.tex_mode,
        args.max_tex_dim,
        catalog_path=args.catalog,
        low_ram=args.low_ram,
        preset_out=args.preset_out,
        repack_meshes=args.repack_meshes,
    )
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
