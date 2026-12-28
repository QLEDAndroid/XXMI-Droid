#!/usr/bin/env python3
"""Real DDS (BC7/BC6H/BC3/BC1) & JPG/PNG -> RGBA8 / ASTC texture transcoder for xxmi-transpile."""
from __future__ import annotations

import shutil
import struct
import subprocess
import tempfile
from dataclasses import dataclass
from pathlib import Path
from PIL import Image

# Vulkan VkFormat numeric constants
VK_FORMAT_R8G8B8A8_UNORM        = 37
VK_FORMAT_R8G8B8A8_SRGB         = 43
VK_FORMAT_ASTC_4x4_UNORM_BLOCK  = 157
VK_FORMAT_ASTC_4x4_SRGB_BLOCK   = 158
VK_FORMAT_ASTC_6x6_UNORM_BLOCK  = 165
VK_FORMAT_ASTC_6x6_SRGB_BLOCK   = 166
VK_FORMAT_ASTC_4x4_SFLOAT_BLOCK = 1000066000

SRGB_DXGI_FORMATS = {29, 72, 75, 78, 99}  # R8G8B8A8_SRGB, BC1/2/3/7_SRGB
HDR_DXGI_FORMATS  = {95, 96}              # BC6H_UF16, BC6H_SF16


@dataclass
class TranscodedTexture:
    payload: bytes
    width: int
    height: int
    mip_levels: int
    vk_format: int
    vk_format_name: str
    color_space: str  # "srgb", "linear", "hdr"
    backend: str      # "astcenc" or "rgba8_pillow"


def detect_dds_colorspace(path: Path) -> str:
    data = path.read_bytes()[:148]
    if len(data) >= 148 and data[:4] == b"DDS " and data[84:88] == b"DX10":
        dxgi = struct.unpack_from("<I", data, 128)[0]
        if dxgi in SRGB_DXGI_FORMATS:
            return "srgb"
        if dxgi in HDR_DXGI_FORMATS:
            return "hdr"
        return "linear"
    # Fallback heuristic from filename for legacy DX9 DDS / JPG
    name = path.name.lower()
    if "diffuse" in name or "albedo" in name:
        return "srgb"
    return "linear"


def find_astcenc() -> str | None:
    for cand in ("astcenc", "astcenc-avx2", "astcenc-sse4.1", "astcenc-neon"):
        found = shutil.which(cand)
        if found:
            return found
    return None


def transcode_texture(
    src_path: Path,
    mode: str = "auto",          # "auto" | "astc" | "rgba8"
    block_size: str = "4x4",     # "4x4" | "6x6"
    max_dim: int = 0,            # 0 = keep native resolution
    allow_astc_hdr: bool = True,
    low_ram: bool = False,
) -> TranscodedTexture:
    if low_ram:
        block_size = "6x6"
        if max_dim <= 0:
            max_dim = 1024

    color_space = detect_dds_colorspace(src_path) if src_path.suffix.lower() == ".dds" else (
        "srgb" if "diffuse" in src_path.name.lower() else "linear"
    )

    with Image.open(src_path) as im:
        im = im.convert("RGBA")
        if max_dim > 0 and max(im.size) > max_dim:
            im.thumbnail((max_dim, max_dim), Image.Resampling.LANCZOS)
        w, h = im.size

        astc_bin = find_astcenc() if mode in ("auto", "astc") else None
        if mode == "astc" and not astc_bin:
            raise RuntimeError("astcenc binary not found on PATH; use --tex-mode rgba8 or install astcenc.")

        if astc_bin:
            with tempfile.TemporaryDirectory() as tmp:
                tmp_png = Path(tmp) / "in.png"
                tmp_astc = Path(tmp) / "out.astc"
                try:
                    im.save(tmp_png, format="PNG")
                    if color_space == "srgb":
                        flag = "-cs"
                        vk_fmt = VK_FORMAT_ASTC_4x4_SRGB_BLOCK if block_size == "4x4" else VK_FORMAT_ASTC_6x6_SRGB_BLOCK
                        vk_name = f"VK_FORMAT_ASTC_{block_size}_SRGB_BLOCK"
                    elif color_space == "hdr" and allow_astc_hdr and block_size == "4x4":
                        flag = "-ch"
                        vk_fmt = VK_FORMAT_ASTC_4x4_SFLOAT_BLOCK
                        vk_name = "VK_FORMAT_ASTC_4x4_SFLOAT_BLOCK"
                    else:
                        flag = "-cl"
                        vk_fmt = VK_FORMAT_ASTC_4x4_UNORM_BLOCK if block_size == "4x4" else VK_FORMAT_ASTC_6x6_UNORM_BLOCK
                        vk_name = f"VK_FORMAT_ASTC_{block_size}_UNORM_BLOCK"

                    subprocess.run(
                        [astc_bin, flag, str(tmp_png), str(tmp_astc), block_size, "-medium"],
                        check=True,
                        capture_output=True,
                    )
                    raw_astc = tmp_astc.read_bytes()
                    payload = raw_astc[16:]
                finally:
                    tmp_png.unlink(missing_ok=True)
                    tmp_astc.unlink(missing_ok=True)
                # Strip 16-byte .astc file header -> raw ASTC blocks ready for vkCmdCopyBufferToImage
                return TranscodedTexture(
                    payload=payload,
                    width=w, height=h, mip_levels=1,
                    vk_format=vk_fmt, vk_format_name=vk_name,
                    color_space=color_space, backend="astcenc",
                )

        # Zero-dependency RGBA8 fallback (exact 4 bytes/pixel, ready for VkImage upload)
        raw_rgba = im.tobytes("raw", "RGBA")
        if color_space == "srgb":
            vk_fmt, vk_name = VK_FORMAT_R8G8B8A8_SRGB, "VK_FORMAT_R8G8B8A8_SRGB"
        else:
            vk_fmt, vk_name = VK_FORMAT_R8G8B8A8_UNORM, "VK_FORMAT_R8G8B8A8_UNORM"
        return TranscodedTexture(
            payload=raw_rgba,
            width=w, height=h, mip_levels=1,
            vk_format=vk_fmt, vk_format_name=vk_name,
            color_space=color_space, backend="rgba8_pillow",
        )
