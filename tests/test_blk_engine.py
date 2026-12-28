import os
import shutil
import struct
import subprocess
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent


def encode_adrp(rd: int, pc: int, target_va: int) -> int:
    imm_pages = ((target_va & ~0xFFF) - (pc & ~0xFFF)) >> 12
    imm21 = imm_pages & 0x1FFFFF
    immlo = imm21 & 0x3
    immhi = (imm21 >> 2) & 0x7FFFF
    return 0x90000000 | (immlo << 29) | (immhi << 5) | (rd & 0x1F)


def encode_add_imm12(rd: int, rn: int, imm12: int) -> int:
    return 0x91000000 | ((imm12 & 0xFFF) << 10) | ((rn & 0x1F) << 5) | (rd & 0x1F)


def build_synthetic_arm64_elf(
    shift_row: bytes,
    key: bytes,
    mul: bytes,
    sbox: bytes,
    stream_key: bytes,
) -> bytes:
    # Layout:
    # 0x0000: ELF64 header (64B)
    # 0x0100: .shstrtab
    # 0x0200: .rodata (VA 0x10200)
    # 0x1000: .text (VA 0x11000)
    # 0x1200: section headers (4 * 64B)
    shstrtab = b"\x00.shstrtab\x00.rodata\x00.text\x00"
    rodata_va = 0x10200
    text_va = 0x11000

    rodata = bytearray(1024)
    off_sbox = 0x40
    off_shift = 0x180
    off_key = 0x1C0
    off_mul = 0x200
    off_stream = 0x240
    rodata[off_sbox : off_sbox + 256] = sbox
    rodata[off_shift : off_shift + 16] = shift_row
    rodata[off_key : off_key + 16] = key
    rodata[off_mul : off_mul + 16] = mul
    rodata[off_stream : off_stream + 16] = stream_key

    # Emit ADRP + ADD pairs in .text referencing all 5 tables in one function
    insns = []
    pc = text_va
    for idx, off in enumerate([off_sbox, off_shift, off_key, off_mul, off_stream]):
        target = rodata_va + off
        reg = idx + 1
        insns.append(encode_adrp(reg, pc, target))
        pc += 4
        insns.append(encode_add_imm12(reg, reg, target & 0xFFF))
        pc += 4
    text = b"".join(struct.pack("<I", i) for i in insns)

    buf = bytearray(0x1400)
    # ELF64 header
    buf[0:4] = b"\x7fELF"
    buf[4] = 2  # ELFCLASS64
    buf[5] = 1  # ELFDATA2LSB
    buf[6] = 1  # EV_CURRENT
    struct.pack_into("<HHIQQQIHHHHHH", buf, 16, 3, 183, 1, 0, 0, 0x1200, 0, 64, 0, 0, 64, 4, 1)

    buf[0x100 : 0x100 + len(shstrtab)] = shstrtab
    buf[0x200 : 0x200 + len(rodata)] = rodata
    buf[0x1000 : 0x1000 + len(text)] = text

    def write_shdr(index: int, name_off: int, sh_type: int, sh_flags: int, addr: int, offset: int, size: int) -> None:
        struct.pack_into(
            "<IIQQQQIIQQ",
            buf,
            0x1200 + index * 64,
            name_off,
            sh_type,
            sh_flags,
            addr,
            offset,
            size,
            0,
            0,
            16,
            0,
        )

    write_shdr(0, 0, 0, 0, 0, 0, 0)
    write_shdr(1, 1, 3, 0, 0, 0x100, len(shstrtab))
    write_shdr(2, 11, 1, 2, rodata_va, 0x200, len(rodata))
    write_shdr(3, 19, 1, 6, text_va, 0x1000, len(text))
    return bytes(buf)


def detect_tables_from_arm64_elf(elf_bytes: bytes) -> dict:
    assert elf_bytes[:4] == b"\x7fELF"
    e_machine = struct.unpack_from("<H", elf_bytes, 18)[0]
    assert e_machine == 183
    e_shoff = struct.unpack_from("<Q", elf_bytes, 40)[0]
    e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHH", elf_bytes, 58)

    def read_sh(idx: int):
        return struct.unpack_from("<IIQQQQIIQQ", elf_bytes, e_shoff + idx * e_shentsize)

    str_sh = read_sh(e_shstrndx)
    shstrtab = elf_bytes[str_sh[4] : str_sh[4] + str_sh[5]]

    sections = {}
    for i in range(e_shnum):
        sh = read_sh(i)
        end = shstrtab.index(0, sh[0])
        name = shstrtab[sh[0] : end].decode("ascii")
        sections[name] = sh

    ro_sh = sections[".rodata"]
    tx_sh = sections[".text"]
    ro_va, ro_off, ro_size = ro_sh[3], ro_sh[4], ro_sh[5]
    tx_va, tx_off, tx_size = tx_sh[3], tx_sh[4], tx_sh[5]
    rodata = elf_bytes[ro_off : ro_off + ro_size]
    text = elf_bytes[tx_off : tx_off + tx_size]

    sbox_vas = set()
    for i in range(0, len(rodata) - 255, 4):
        win = rodata[i : i + 256]
        if len(set(win)) == 256 and sum(1 for j, b in enumerate(win) if b == j) <= 16:
            sbox_vas.add(ro_va + i)

    shift_vas = set()
    for i in range(0, len(rodata) - 15, 4):
        win = rodata[i : i + 16]
        if set(win) == set(range(16)) and list(win) != list(range(16)):
            shift_vas.add(ro_va + i)

    pending = {}
    targets = []
    for idx in range(0, len(text), 4):
        insn = struct.unpack_from("<I", text, idx)[0]
        pc = tx_va + idx
        if (insn & 0x9F000000) == 0x90000000:
            rd = insn & 0x1F
            imm21 = (((insn >> 5) & 0x7FFFF) << 2) | ((insn >> 29) & 0x3)
            if imm21 & 0x100000:
                imm21 -= 0x200000
            pending[rd] = ((pc & ~0xFFF) + (imm21 << 12), idx // 4)
        elif (insn & 0xFF800000) == 0x91000000:
            rn = (insn >> 5) & 0x1F
            if rn in pending and (idx // 4) - pending[rn][1] <= 12:
                target = pending[rn][0] + ((insn >> 10) & 0xFFF)
                if ro_va <= target < ro_va + ro_size:
                    targets.append(target)

    sbox_va = next(t for t in targets if t in sbox_vas)
    shift_va = next(t for t in targets if t in shift_vas)
    others = [t for t in targets if t not in (sbox_va, shift_va)]
    return {
        "sbox": rodata[sbox_va - ro_va : sbox_va - ro_va + 256],
        "shift_row": rodata[shift_va - ro_va : shift_va - ro_va + 16],
        "others": [rodata[t - ro_va : t - ro_va + 16] for t in others],
    }


class TestBlkEngine(unittest.TestCase):
    def test_native_cpp20_blk_codec_and_ooz_roundtrip(self) -> None:
        gxx = shutil.which("g++")
        if not gxx:
            self.skipTest("g++ not available")

        with tempfile.TemporaryDirectory() as tmpdir:
            ooz_dir = Path(tmpdir)
            for src_name, obj_name in [
                ("kraken.cpp", "kraken.o"),
                ("bitknit.cpp", "bitknit.o"),
                ("lzna.cpp", "lzna.o"),
            ]:
                subprocess.run(
                    [
                        gxx,
                        "-std=c++20",
                        "-O2",
                        "-DOOZ_NO_MAIN",
                        "-I",
                        str(REPO_ROOT / "native/third_party/ooz"),
                        "-c",
                        str(REPO_ROOT / "native/third_party/ooz" / src_name),
                        "-o",
                        str(ooz_dir / obj_name),
                    ],
                    check=True,
                )

            bin_path = ooz_dir / "test_xxmi_blk"
            subprocess.run(
                [
                    gxx,
                    "-std=c++20",
                    "-O2",
                    "-Wall",
                    "-Wextra",
                    "-Werror",
                    "-I",
                    str(REPO_ROOT / "native/blk/include"),
                    str(REPO_ROOT / "native/tests/test_xxmi_blk.cpp"),
                    str(REPO_ROOT / "native/blk/src/xxmi_blk.cpp"),
                    str(ooz_dir / "kraken.o"),
                    str(ooz_dir / "bitknit.o"),
                    str(ooz_dir / "lzna.o"),
                    "-o",
                    str(bin_path),
                ],
                check=True,
            )
            res = subprocess.run([str(bin_path)], capture_output=True, text=True, check=True)
            self.assertIn("ALL XXMI_BLK NATIVE TESTS PASSED", res.stdout)

    def test_arm64_elf_mhy1_invariant_and_xref_detection(self) -> None:
        shift_row = bytes((i * 5 + 3) & 15 for i in range(16))
        key = bytes(0xA5 ^ (i * 17) for i in range(16))
        mul = bytes((i * 2 + 1) | 1 for i in range(16))
        sbox = bytes((i * 167 + 43) & 255 for i in range(256))
        stream_key = bytes((0x3C + i * 11) & 255 for i in range(16))

        elf_bytes = build_synthetic_arm64_elf(shift_row, key, mul, sbox, stream_key)
        detected = detect_tables_from_arm64_elf(elf_bytes)
        self.assertEqual(detected["sbox"], sbox)
        self.assertEqual(detected["shift_row"], shift_row)
        self.assertEqual(detected["others"][:3], [key, mul, stream_key])


if __name__ == "__main__":
    unittest.main()
