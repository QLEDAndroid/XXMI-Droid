"""Cross-pass SkinnedMeshRenderer (SMR) rig merger for Android Vulkan skinning."""
from __future__ import annotations

import struct
from dataclasses import dataclass, field


@dataclass(frozen=True)
class SmrPassStream:
    pass_name: str
    vertex_data: bytes
    vertex_stride: int
    blend_data: bytes
    blend_stride: int = 32  # default: 4x float32 weights + 4x uint32 bone indices
    index_data: bytes = b""
    index_elem_size: int = 4  # 2 (R16_UINT) or 4 (R32_UINT)
    bone_count: int = 256
    weights_offset: int = 0
    indices_offset: int = 16
    indices_are_u16: bool = False


@dataclass
class RigMergeReport:
    passes_merged: int
    total_vertices: int
    total_indices: int
    weights_normalized: int
    out_of_bounds_bones: int
    warnings: list[str] = field(default_factory=list)


@dataclass
class MergedSmrRig:
    vertex_data: bytes
    vertex_stride: int
    blend_data: bytes
    blend_stride: int  # 32B: <4f4I
    index_data: bytes  # <I (R32_UINT)
    report: RigMergeReport


def normalize_bone_weights(
    weights: tuple[float, float, float, float],
    indices: tuple[int, int, int, int],
    bone_count: int,
) -> tuple[tuple[float, float, float, float], tuple[int, int, int, int], bool, int]:
    """Clamp out-of-bounds bone indices and normalize weights so sum == 1.0."""
    w = [max(0.0, float(x)) for x in weights]
    idx = list(indices)
    oob = 0

    for i in range(4):
        if idx[i] < 0 or idx[i] >= bone_count:
            if w[i] > 0.0:
                oob += 1
            idx[i] = 0
            w[i] = 0.0

    total = sum(w)
    was_normalized = False
    if total <= 1e-8:
        w = [1.0, 0.0, 0.0, 0.0]
        idx[0] = 0
        was_normalized = True
    elif abs(total - 1.0) > 1e-5:
        inv = 1.0 / total
        w = [x * inv for x in w]
        was_normalized = True

    return (w[0], w[1], w[2], w[3]), (idx[0], idx[1], idx[2], idx[3]), was_normalized, oob


def merge_smr_passes(passes: list[SmrPassStream]) -> MergedSmrRig:
    """Merge multi-pass SMR vertex/blendweight/index streams into a unified layout."""
    if not passes:
        raise ValueError("At least one SMR pass stream is required")

    target_v_stride = passes[0].vertex_stride
    if target_v_stride <= 0:
        raise ValueError(f"Invalid vertex_stride: {target_v_stride}")

    unified_vb = bytearray()
    unified_blend = bytearray()
    unified_ib = bytearray()
    warnings: list[str] = []

    base_vertex = 0
    weights_normalized = 0
    oob_bones = 0

    for p in passes:
        if p.vertex_stride != target_v_stride:
            raise ValueError(
                f"Pass '{p.pass_name}' vertex_stride {p.vertex_stride} != {target_v_stride}"
            )
        if len(p.vertex_data) % p.vertex_stride != 0:
            raise ValueError(
                f"Pass '{p.pass_name}' vertex_data size {len(p.vertex_data)} not divisible by {p.vertex_stride}"
            )
        if p.blend_stride < 24 or len(p.blend_data) % p.blend_stride != 0:
            raise ValueError(
                f"Pass '{p.pass_name}' invalid blend_data ({len(p.blend_data)} B, stride {p.blend_stride})"
            )

        v_count = len(p.vertex_data) // p.vertex_stride
        b_count = len(p.blend_data) // p.blend_stride
        if v_count != b_count:
            raise ValueError(
                f"Pass '{p.pass_name}' vertex count ({v_count}) != blend count ({b_count})"
            )

        unified_vb.extend(p.vertex_data)

        idx_fmt = "<4H" if p.indices_are_u16 else "<4I"
        for vi in range(v_count):
            boff = vi * p.blend_stride
            raw_w = struct.unpack_from("<4f", p.blend_data, boff + p.weights_offset)
            raw_i = struct.unpack_from(idx_fmt, p.blend_data, boff + p.indices_offset)
            nw, ni, norm_flag, oob = normalize_bone_weights(raw_w, raw_i, p.bone_count)
            if norm_flag:
                weights_normalized += 1
            if oob > 0:
                oob_bones += oob
                warnings.append(
                    f"Pass '{p.pass_name}' vertex {vi}: {oob} out-of-bounds bone index(es) clamped to 0"
                )
            unified_blend.extend(struct.pack("<4f4I", *nw, *ni))

        if p.index_data:
            if p.index_elem_size not in (2, 4):
                raise ValueError(f"Unsupported index_elem_size: {p.index_elem_size}")
            if len(p.index_data) % p.index_elem_size != 0:
                raise ValueError(f"Pass '{p.pass_name}' index_data not aligned to elem_size")
            elem_fmt = "<H" if p.index_elem_size == 2 else "<I"
            idx_count = len(p.index_data) // p.index_elem_size
            for ii in range(idx_count):
                (val,) = struct.unpack_from(elem_fmt, p.index_data, ii * p.index_elem_size)
                if val >= v_count:
                    raise ValueError(
                        f"Pass '{p.pass_name}' index {val} out of bounds for {v_count} vertices"
                    )
                unified_ib.extend(struct.pack("<I", val + base_vertex))

        base_vertex += v_count

    return MergedSmrRig(
        vertex_data=bytes(unified_vb),
        vertex_stride=target_v_stride,
        blend_data=bytes(unified_blend),
        blend_stride=32,
        index_data=bytes(unified_ib),
        report=RigMergeReport(
            passes_merged=len(passes),
            total_vertices=base_vertex,
            total_indices=len(unified_ib) // 4,
            weights_normalized=weights_normalized,
            out_of_bounds_bones=oob_bones,
            warnings=warnings,
        ),
    )
