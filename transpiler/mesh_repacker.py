"""ZzzMeshWire vertex/index buffer repacker with 16-byte alignment and AABB calculation."""
from __future__ import annotations

import struct
from dataclasses import dataclass


def align16(n: int) -> int:
    return (n + 15) & ~15


@dataclass(frozen=True)
class RepackedVertexBuffer:
    data: bytes
    stride: int
    vertex_count: int
    unpadded_bytes: int
    aligned_bytes: int
    bbox_min: tuple[float, float, float]
    bbox_max: tuple[float, float, float]


@dataclass(frozen=True)
class RepackedIndexBuffer:
    data: bytes
    elem_size: int
    index_count: int
    unpadded_bytes: int
    aligned_bytes: int
    max_index: int


def compute_aabb(
    vb: bytes,
    stride: int,
    pos_offset: int = 0,
) -> tuple[tuple[float, float, float], tuple[float, float, float]]:
    """Compute (min_xyz, max_xyz) bounding box from float32 positions in a vertex buffer."""
    if stride < pos_offset + 12 or len(vb) < stride:
        return (0.0, 0.0, 0.0), (0.0, 0.0, 0.0)

    v_count = len(vb) // stride
    min_x = min_y = min_z = float("inf")
    max_x = max_y = max_z = float("-inf")

    for i in range(v_count):
        x, y, z = struct.unpack_from("<3f", vb, i * stride + pos_offset)
        if x < min_x:
            min_x = x
        if y < min_y:
            min_y = y
        if z < min_z:
            min_z = z
        if x > max_x:
            max_x = x
        if y > max_y:
            max_y = y
        if z > max_z:
            max_z = z

    return (min_x, min_y, min_z), (max_x, max_y, max_z)


def repack_vertex_buffer(
    vb: bytes,
    stride: int,
    pos_offset: int = 0,
) -> RepackedVertexBuffer:
    """Validate stride, compute AABB, and repack vertex buffer with 16-byte alignment."""
    if stride <= 0:
        raise ValueError(f"Vertex stride must be positive, got {stride}")
    if len(vb) % stride != 0:
        raise ValueError(f"Vertex buffer size {len(vb)} is not a multiple of stride {stride}")

    v_count = len(vb) // stride
    bbox_min, bbox_max = compute_aabb(vb, stride, pos_offset=pos_offset)
    aligned_len = align16(len(vb))
    pad = aligned_len - len(vb)
    packed = vb + (b"\x00" * pad) if pad else vb

    return RepackedVertexBuffer(
        data=packed,
        stride=stride,
        vertex_count=v_count,
        unpadded_bytes=len(vb),
        aligned_bytes=len(packed),
        bbox_min=bbox_min,
        bbox_max=bbox_max,
    )


def repack_index_buffer(
    ib: bytes,
    elem_size: int = 4,
    vertex_count: int | None = None,
) -> RepackedIndexBuffer:
    """Validate element size and repack index buffer with 16-byte alignment."""
    if elem_size not in (2, 4):
        raise ValueError(f"Index elem_size must be 2 or 4, got {elem_size}")
    if len(ib) % elem_size != 0:
        raise ValueError(f"Index buffer size {len(ib)} is not a multiple of elem_size {elem_size}")

    idx_count = len(ib) // elem_size
    fmt = "<H" if elem_size == 2 else "<I"
    max_idx = 0
    for i in range(idx_count):
        (val,) = struct.unpack_from(fmt, ib, i * elem_size)
        if val > max_idx:
            max_idx = val
        if vertex_count is not None and val >= vertex_count:
            raise ValueError(f"Index {val} out of bounds for vertex_count={vertex_count}")

    aligned_len = align16(len(ib))
    pad = aligned_len - len(ib)
    packed = ib + (b"\x00" * pad) if pad else ib

    return RepackedIndexBuffer(
        data=packed,
        elem_size=elem_size,
        index_count=idx_count,
        unpadded_bytes=len(ib),
        aligned_bytes=len(packed),
        max_index=max_idx,
    )
