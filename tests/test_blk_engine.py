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


def encode_ldr_xt(rt: int, rn: int, imm12_scaled: int) -> int:
    return 0xF9400000 | ((imm12_scaled & 0xFFF) << 10) | ((rn & 0x1F) << 5) | (rt & 0x1F)


def encode_ldr_qt(qt: int, rn: int, imm12_scaled: int) -> int:
    return 0x3DC00000 | ((imm12_scaled & 0xFFF) << 10) | ((rn & 0x1F) << 5) | (qt & 0x1F)


def generate_gf256_tables() -> tuple[bytes, bytes]:
    exp = bytearray(256)
    log = bytearray(256)
    x = 1
    for i in range(255):
        exp[i] = x
        log[x] = i
        x2 = (x << 1) ^ (0x11B if (x & 0x80) else 0)
        x = (x2 ^ x) & 0xFF
    return bytes(exp), bytes(log)


def gf_mul(a: int, b: int, exp: bytes, log: bytes) -> int:
    if a == 0 or b == 0:
        return 0
    return exp[(log[a] + log[b]) % 255]


def gf_inv(a: int, exp: bytes, log: bytes) -> int:
    if a == 0:
        return 0
    return exp[(255 - log[a]) % 255]


def mhy1_encrypt_chunk(
    plain16: bytes,
    shift_row: bytes,
    key: bytes,
    mul: bytes,
    sbox: bytes,
    exp: bytes,
    log: bytes,
) -> bytes:
    inv_sbox = bytearray(1024)
    for k in range(4):
        for i in range(256):
            inv_sbox[k * 256 + sbox[k * 256 + i]] = i
    inv_mul = [gf_inv(m if m else 1, exp, log) for m in mul]
    block = bytearray(plain16)
    for row in range(3):
        sr = shift_row[row * 16 : (row + 1) * 16]
        tmp = bytearray(16)
        for j in range(16):
            u = gf_mul(block[j] ^ key[j & 7], inv_mul[j & 7], exp, log)
            x = inv_sbox[(j & 3) * 256 + u]
            tmp[sr[j]] = x
        block = tmp
    return bytes(block)


def mhy1_decrypt_chunk(
    enc16: bytes,
    shift_row: bytes,
    key: bytes,
    mul: bytes,
    sbox: bytes,
    exp: bytes,
    log: bytes,
) -> bytes:
    block = bytearray(enc16)
    for row in (2, 1, 0):
        sr = shift_row[row * 16 : (row + 1) * 16]
        tmp = bytearray(16)
        for j in range(16):
            x = block[sr[j]]
            s = sbox[(j & 3) * 256 + x]
            tmp[j] = gf_mul(s, mul[j & 7] if mul[j & 7] else 1, exp, log) ^ key[j & 7]
        block = tmp
    return bytes(block)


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
    # 0x0200: .rodata (VA 0x10200, 4096B)
    # 0x2000: .text   (VA 0x12000, 0x3800B)
    # 0x6000: section headers (4 * 64B)
    shstrtab = b"\x00.shstrtab\x00.rodata\x00.text\x00"
    rodata_va = 0x10200
    text_va = 0x12000

    exp, log = generate_gf256_tables()
    rodata = bytearray(4096)

    # Contiguous 1,584-byte block at offset 0x40 (unaligned to 256B on purpose)
    off_block = 0x40
    rodata[off_block : off_block + 256] = exp
    rodata[off_block + 256 : off_block + 512] = log
    rodata[off_block + 512 : off_block + 1536] = sbox
    rodata[off_block + 1536 : off_block + 1584] = shift_row

    # Extra 8-byte key/mul (8-byte aligned for LDR Xt, 16-byte aligned for LDR Qt)
    off_key = 0x700
    off_mul = 0x710
    rodata[off_key : off_key + 8] = key
    rodata[off_mul : off_mul + 8] = mul

    # FIPS-197 AES RCON (8 bytes), distractor stream_key, and real stream_key
    off_rcon = 0x740
    rodata[off_rcon : off_rcon + 8] = bytes([0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80])
    off_fake_stream = 0x800
    rodata[off_fake_stream : off_fake_stream + 256] = bytes((i ^ 0x55) for i in range(256))
    off_stream = 0x900
    rodata[off_stream : off_stream + 256] = stream_key

    # Build .text:
    # - Near pc=text_va + 0x20: key (LDR Xt) & mul (LDR Qt) within pc±256
    # - At pc_sbox=text_va + 0x60: sbox_va (ADRP + ADD)
    # - At pc_sbox + 0x200: fake_stream (ADRP + ADD, farther from RCON)
    # - At pc_sbox + 0x1000: RCON (ADRP + LDR Xt)
    # - At pc_sbox + 0x1040: real stream_key (ADRP + ADD, closest to RCON)
    text = bytearray(0x3800)

    def emit_adrp_add(off_bytes: int, reg: int, target_va: int) -> None:
        pc = text_va + off_bytes
        struct.pack_into("<I", text, off_bytes, encode_adrp(reg, pc, target_va))
        struct.pack_into("<I", text, off_bytes + 4, encode_add_imm12(reg, reg, target_va & 0xFFF))

    def emit_adrp_ldr_xt(off_bytes: int, reg: int, target_va: int) -> None:
        pc = text_va + off_bytes
        struct.pack_into("<I", text, off_bytes, encode_adrp(reg, pc, target_va))
        struct.pack_into("<I", text, off_bytes + 4, encode_ldr_xt(reg, reg, (target_va & 0xFFF) >> 3))

    def emit_adrp_ldr_qt(off_bytes: int, reg: int, target_va: int) -> None:
        pc = text_va + off_bytes
        struct.pack_into("<I", text, off_bytes, encode_adrp(reg, pc, target_va))
        struct.pack_into("<I", text, off_bytes + 4, encode_ldr_qt(0, reg, (target_va & 0xFFF) >> 4))

    emit_adrp_ldr_xt(0x20, 1, rodata_va + off_key)
    emit_adrp_ldr_qt(0x30, 2, rodata_va + off_mul)
    emit_adrp_add(0x60, 3, rodata_va + off_block + 512)  # sbox_va
    emit_adrp_add(0x260, 4, rodata_va + off_fake_stream)
    emit_adrp_ldr_xt(0x1060, 5, rodata_va + off_rcon)
    emit_adrp_add(0x10A0, 6, rodata_va + off_stream)

    buf = bytearray(0x6200)
    buf[0:4] = b"\x7fELF"
    buf[4] = 2
    buf[5] = 1
    buf[6] = 1
    struct.pack_into("<HHIQQQIHHHHHH", buf, 16, 3, 183, 1, 0, 0, 0x6000, 0, 64, 0, 0, 64, 4, 1)

    buf[0x100 : 0x100 + len(shstrtab)] = shstrtab
    buf[0x200 : 0x200 + len(rodata)] = rodata
    buf[0x2000 : 0x2000 + len(text)] = text

    def write_shdr(index: int, name_off: int, sh_type: int, sh_flags: int, addr: int, offset: int, size: int) -> None:
        struct.pack_into(
            "<IIQQQQIIQQ",
            buf,
            0x6000 + index * 64,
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
    write_shdr(3, 19, 1, 6, text_va, 0x2000, len(text))
    return bytes(buf)


def detect_tables_from_arm64_elf(elf_bytes: bytes, header_sample: bytes) -> dict:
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

    exp, log = generate_gf256_tables()
    blocks = []
    for p in range(0, len(rodata) - 1584 + 1):
        if rodata[p : p + 255] != exp[:255]:
            continue
        if rodata[p + 257 : p + 512] != log[1:256]:
            continue
        sbox = rodata[p + 512 : p + 1536]
        if any(len(set(sbox[k * 256 : (k + 1) * 256])) != 256 for k in range(4)):
            continue
        sr = rodata[p + 1536 : p + 1584]
        if any(set(sr[r * 16 : (r + 1) * 16]) != set(range(16)) for r in range(3)):
            continue
        blocks.append((ro_va + p, ro_va + p + 256, ro_va + p + 512, ro_va + p + 1536, sbox, sr))

    assert blocks, "Expected 1584B contiguous .rodata block"

    def scan_xrefs(start_pc: int, end_pc: int, page_filter=None):
        read_start = max(tx_va, start_pc - 128) & ~3
        read_end = min(tx_va + tx_size, end_pc + 4) & ~3
        pending = {}
        out = []
        for pc in range(read_start, read_end, 4):
            insn = struct.unpack_from("<I", text, pc - tx_va)[0]
            if (insn & 0x9F000000) == 0x90000000:
                rd = insn & 0x1F
                imm21 = (((insn >> 5) & 0x7FFFF) << 2) | ((insn >> 29) & 0x3)
                if imm21 & 0x100000:
                    imm21 -= 0x200000
                page = (pc & ~0xFFF) + (imm21 << 12)
                if page_filter is None or page in page_filter:
                    pending[rd] = (page, pc)
                else:
                    pending.pop(rd, None)
            else:
                op = insn & 0xFFC00000
                rn = (insn >> 5) & 0x1F
                imm12 = (insn >> 10) & 0xFFF
                is_add = False
                clears_rd = False
                if op == 0x91000000:
                    imm_off, is_add, clears_rd = imm12, True, True
                elif op == 0x3DC00000:
                    imm_off = imm12 << 4
                elif op == 0xF9400000:
                    imm_off, clears_rd = imm12 << 3, True
                elif op == 0xFD400000:
                    imm_off = imm12 << 3
                elif op == 0xB9400000:
                    imm_off, clears_rd = imm12 << 2, True
                else:
                    continue
                if start_pc <= pc <= end_pc and rn in pending and 0 <= pc - pending[rn][1] <= 128:
                    target = pending[rn][0] + imm_off
                    if ro_va <= target < ro_va + ro_size:
                        out.append((pc, target, is_add))
                if clears_rd:
                    pending.pop(insn & 0x1F, None)
        return out

    sbox_pages = {b[2] & ~0xFFF for b in blocks}
    sbox_map = {b[2]: b for b in blocks}
    p1_xrefs = [x for x in scan_xrefs(tx_va, tx_va + tx_size - 4, sbox_pages) if x[1] in sbox_map]
    assert p1_xrefs

    rcon = bytes([0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80])
    assert header_sample[:4] == b"mhy1"
    chunk = header_sample[12:28]

    for pc, sbox_va, _ in p1_xrefs:
        exp_va, log_va, _, sr_va, sbox, sr = sbox_map[sbox_va]
        skip = {exp_va, log_va, sbox_va, sr_va}
        near = scan_xrefs(pc - 256, pc + 256)
        extras = list(dict.fromkeys(t for _, t, _ in near if t not in skip and t - ro_va + 8 <= len(rodata)))
        assert len(extras) >= 2

        fwd = scan_xrefs(pc, pc + 12288)
        rcon_pc = next((fx_pc for fx_pc, t, _ in fwd if rodata[t - ro_va : t - ro_va + 8] == rcon), None)
        sk_cands = [
            (fx_pc, t)
            for fx_pc, t, is_add in fwd
            if is_add and t - ro_va + 256 <= len(rodata) and len(set(rodata[t - ro_va : t - ro_va + 256])) >= 120
        ]
        sk_target = min(sk_cands, key=lambda item: abs(item[0] - rcon_pc))[1] if rcon_pc is not None else sk_cands[0][1]
        stream_key = rodata[sk_target - ro_va : sk_target - ro_va + 256]

        for i in range(len(extras)):
            for j in range(len(extras)):
                if i == j:
                    continue
                cand_key = rodata[extras[i] - ro_va : extras[i] - ro_va + 8]
                cand_mul = rodata[extras[j] - ro_va : extras[j] - ro_va + 8]
                dec = mhy1_decrypt_chunk(chunk, sr, cand_key, cand_mul, sbox, exp, log)
                if dec[:8] == b"mhynewec":
                    return {
                        "shift_row": sr,
                        "key": cand_key,
                        "mul": cand_mul,
                        "sbox": sbox,
                        "stream_key": stream_key,
                    }
    raise AssertionError("Failed to decode mhynewec")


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
        shift_row = b"".join(bytes((i * (5 + r * 2) + 3 + r) & 15 for i in range(16)) for r in range(3))
        key = bytes(0xA5 ^ (i * 17) for i in range(8))
        mul = bytes((i * 2 + 1) | 1 for i in range(8))
        sbox = b"".join(bytes((i * (167 + k * 2) + 43 + k * 13) & 255 for i in range(256)) for k in range(4))
        stream_key = bytes((0x3C + i * 11) & 255 for i in range(256))

        exp, log = generate_gf256_tables()
        enc_chunk = mhy1_encrypt_chunk(b"mhynewec\x01\x00\x00\x00\x00\x00\x00\x00", shift_row, key, mul, sbox, exp, log)
        header_sample = b"mhy1" + b"\x00" * 8 + enc_chunk + b"\x00" * 36

        elf_bytes = build_synthetic_arm64_elf(shift_row, key, mul, sbox, stream_key)
        detected = detect_tables_from_arm64_elf(elf_bytes, header_sample)
        self.assertEqual(detected["shift_row"], shift_row)
        self.assertEqual(detected["key"], key)
        self.assertEqual(detected["mul"], mul)
        self.assertEqual(detected["sbox"], sbox)
        self.assertEqual(detected["stream_key"], stream_key)


if __name__ == "__main__":
    unittest.main()
