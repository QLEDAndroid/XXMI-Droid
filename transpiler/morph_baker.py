"""Offline vertex morph baker for Shapes.hlsl / XXMI shapekey delta buffers."""
from __future__ import annotations

import math
import re
import struct
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any


@dataclass(frozen=True)
class MorphDelta:
    vertex_index: int
    d_pos: tuple[float, float, float] = (0.0, 0.0, 0.0)
    d_norm: tuple[float, float, float] = (0.0, 0.0, 0.0)
    d_tan: tuple[float, float, float] = (0.0, 0.0, 0.0)


@dataclass
class ShapesMetadata:
    shape_count: int = 0
    vertex_count: int = 0
    shape_names: list[str] = field(default_factory=list)
    default_weights: dict[str, float] = field(default_factory=dict)


@dataclass
class MorphBakeReport:
    vertex_count: int
    applied_shapes: list[str]
    vertices_modified: int
    normals_renormalized: int
    tangents_renormalized: int


def _normalize3(x: float, y: float, z: float) -> tuple[float, float, float]:
    length = math.sqrt(x * x + y * y + z * z)
    if length < 1e-8:
        return (x, y, z)
    inv = 1.0 / length
    return (x * inv, y * inv, z * inv)


def parse_shapes_hlsl(hlsl_text: str) -> ShapesMetadata:
    """Parse Shapes.hlsl defines, shape names, and default static weights."""
    meta = ShapesMetadata()

    m_cnt = re.search(r"#define\s+SHAPE_COUNT\s+(\d+)", hlsl_text)
    if m_cnt:
        meta.shape_count = int(m_cnt.group(1))

    m_vcnt = re.search(r"#define\s+VERTEX_COUNT\s+(\d+)", hlsl_text)
    if m_vcnt:
        meta.vertex_count = int(m_vcnt.group(1))

    # Match comments or defines like: // Shape 0: Smile  or  #define SHAPE_SMILE 0
    for m in re.finditer(r"#define\s+SHAPE_([A-Z0-9_]+)\s+(\d+)", hlsl_text):
        name = m.group(1).lower()
        if name not in ("count", "stride") and name not in meta.shape_names:
            meta.shape_names.append(name)

    for m in re.finditer(r"//\s*shape\s*\d+\s*:\s*([A-Za-z0-9_\-]+)", hlsl_text, re.IGNORECASE):
        name = m.group(1).strip().lower()
        if name and name not in meta.shape_names:
            meta.shape_names.append(name)

    # Match static weight declarations: static const float weight_smile = 0.75; or $smile = 0.75
    for m in re.finditer(
        r"(?:static\s+const\s+float\s+weight_|//\s*default_weight\s+)([A-Za-z0-9_\-]+)\s*=\s*([0-9.\-]+)",
        hlsl_text,
        re.IGNORECASE,
    ):
        name = m.group(1).lower()
        meta.default_weights[name] = float(m.group(2))
        if name not in meta.shape_names:
            meta.shape_names.append(name)

    if meta.shape_count == 0 and meta.shape_names:
        meta.shape_count = len(meta.shape_names)

    return meta


def parse_dense_delta_buffer(
    raw: bytes,
    vertex_count: int,
    has_normal: bool = True,
    has_tangent: bool = True,
) -> list[MorphDelta]:
    """Decode a dense float32 morph delta buffer (dPos [+ dNorm] [+ dTan]) into MorphDeltas."""
    floats_per_vert = 3 + (3 if has_normal else 0) + (3 if has_tangent else 0)
    vert_bytes = floats_per_vert * 4
    expected = vertex_count * vert_bytes
    if len(raw) < expected:
        raise ValueError(f"Dense morph delta buffer too small: {len(raw)} < {expected}")

    deltas: list[MorphDelta] = []
    fmt = "<" + "f" * floats_per_vert
    for i in range(vertex_count):
        vals = struct.unpack_from(fmt, raw, i * vert_bytes)
        d_pos = (vals[0], vals[1], vals[2])
        idx = 3
        d_norm = (0.0, 0.0, 0.0)
        d_tan = (0.0, 0.0, 0.0)
        if has_normal:
            d_norm = (vals[idx], vals[idx + 1], vals[idx + 2])
            idx += 3
        if has_tangent:
            d_tan = (vals[idx], vals[idx + 1], vals[idx + 2])
        if any(abs(v) > 1e-8 for v in (*d_pos, *d_norm, *d_tan)):
            deltas.append(MorphDelta(vertex_index=i, d_pos=d_pos, d_norm=d_norm, d_tan=d_tan))
    return deltas


def bake_morph_deltas(
    base_vb: bytes,
    stride: int,
    shape_deltas: dict[str, list[MorphDelta]],
    weights: dict[str, float],
    pos_offset: int = 0,
    norm_offset: int | None = 12,
    tan_offset: int | None = 24,
) -> tuple[bytes, MorphBakeReport]:
    """Bake active static morph weights directly into base vertex positions/normals/tangents."""
    if stride <= 0 or len(base_vb) % stride != 0:
        raise ValueError(f"Invalid vertex buffer length {len(base_vb)} for stride {stride}")

    vertex_count = len(base_vb) // stride
    out = bytearray(base_vb)
    modified_verts: set[int] = set()
    applied_shapes: list[str] = []

    for shape_name, raw_weight in weights.items():
        w = float(raw_weight)
        if abs(w) < 1e-6:
            continue
        deltas = shape_deltas.get(shape_name)
        if not deltas:
            continue
        applied_shapes.append(shape_name)

        for d in deltas:
            vi = d.vertex_index
            if vi < 0 or vi >= vertex_count:
                continue
            base_off = vi * stride
            modified_verts.add(vi)

            if pos_offset + 12 <= stride:
                px, py, pz = struct.unpack_from("<3f", out, base_off + pos_offset)
                struct.pack_into(
                    "<3f",
                    out,
                    base_off + pos_offset,
                    px + d.d_pos[0] * w,
                    py + d.d_pos[1] * w,
                    pz + d.d_pos[2] * w,
                )

            if norm_offset is not None and norm_offset + 12 <= stride:
                nx, ny, nz = struct.unpack_from("<3f", out, base_off + norm_offset)
                struct.pack_into(
                    "<3f",
                    out,
                    base_off + norm_offset,
                    nx + d.d_norm[0] * w,
                    ny + d.d_norm[1] * w,
                    nz + d.d_norm[2] * w,
                )

            if tan_offset is not None and tan_offset + 12 <= stride:
                tx, ty, tz = struct.unpack_from("<3f", out, base_off + tan_offset)
                struct.pack_into(
                    "<3f",
                    out,
                    base_off + tan_offset,
                    tx + d.d_tan[0] * w,
                    ty + d.d_tan[1] * w,
                    tz + d.d_tan[2] * w,
                )

    norms_renorm = 0
    tans_renorm = 0
    for vi in modified_verts:
        base_off = vi * stride
        if norm_offset is not None and norm_offset + 12 <= stride:
            nx, ny, nz = struct.unpack_from("<3f", out, base_off + norm_offset)
            nnx, nny, nnz = _normalize3(nx, ny, nz)
            struct.pack_into("<3f", out, base_off + norm_offset, nnx, nny, nnz)
            norms_renorm += 1
        if tan_offset is not None and tan_offset + 12 <= stride:
            tx, ty, tz = struct.unpack_from("<3f", out, base_off + tan_offset)
            ntx, nty, ntz = _normalize3(tx, ty, tz)
            struct.pack_into("<3f", out, base_off + tan_offset, ntx, nty, ntz)
            tans_renorm += 1

    return bytes(out), MorphBakeReport(
        vertex_count=vertex_count,
        applied_shapes=applied_shapes,
        vertices_modified=len(modified_verts),
        normals_renormalized=norms_renorm,
        tangents_renormalized=tans_renorm,
    )


def bake_from_shapes_hlsl_file(
    hlsl_path: Path,
    base_vb: bytes,
    stride: int,
    shape_deltas: dict[str, list[MorphDelta]],
    override_weights: dict[str, float] | None = None,
) -> tuple[bytes, MorphBakeReport]:
    meta = parse_shapes_hlsl(hlsl_path.read_text(encoding="utf-8", errors="replace"))
    weights = dict(meta.default_weights)
    if override_weights:
        for k, v in override_weights.items():
            weights[k.lower()] = float(v)
    return bake_morph_deltas(base_vb, stride, shape_deltas, weights)
