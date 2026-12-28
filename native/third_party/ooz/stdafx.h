#pragma once

#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef uint8_t byte;
typedef uint8_t uint8;
typedef uint16_t uint16;
typedef int16_t int16;
typedef uint32_t uint32;
typedef int32_t int32;
typedef uint64_t uint64;
typedef int64_t int64;
typedef unsigned int uint;

#ifndef _MSC_VER
#define __forceinline inline __attribute__((always_inline))
#define __int64 int64_t
#define _byteswap_ushort(x) __builtin_bswap16((uint16_t)(x))
#define _byteswap_ulong(x) __builtin_bswap32((uint32_t)(x))
#define _byteswap_uint64(x) __builtin_bswap64((uint64_t)(x))

static inline unsigned char _BitScanForward(unsigned long* Index, unsigned long Mask) {
    if (Mask == 0) return 0;
    *Index = (unsigned long)__builtin_ctzl(Mask);
    return 1;
}

static inline unsigned char _BitScanReverse(unsigned long* Index, unsigned long Mask) {
    if (Mask == 0) return 0;
    *Index = (unsigned long)((sizeof(unsigned long) * 8 - 1) - __builtin_clzl(Mask));
    return 1;
}

static inline uint32_t _rotl(uint32_t value, int shift) {
    shift &= 31;
    return shift ? ((value << shift) | (value >> (32 - shift))) : value;
}

static inline uint32_t _rotr(uint32_t value, int shift) {
    shift &= 31;
    return shift ? ((value >> shift) | (value << (32 - shift))) : value;
}
#endif

#if (defined(__x86_64__) || defined(_M_X64) || defined(__i386__)) && !defined(OOZ_FORCE_PORTABLE_SIMD)
#include <emmintrin.h>
#include <xmmintrin.h>
#else
// Portable 128-bit SIMD shims for ARM64 / non-x86 targets
typedef struct __m128i {
    uint8_t u8[16];
} __m128i;

typedef struct __m128 {
    float f32[4];
} __m128;

typedef struct __m64 {
    uint64_t u64;
} __m64;

#define _MM_HINT_T0 0
static inline void _mm_prefetch(const void* p, int /*hint*/) {
    __builtin_prefetch(p, 0, 3);
}

static inline __m128i _mm_set1_epi8(char a) {
    __m128i r;
    memset(r.u8, (uint8_t)a, 16);
    return r;
}

static inline __m128i _mm_set1_epi32(int a) {
    __m128i r;
    uint32_t v = (uint32_t)a;
    for (int i = 0; i < 4; ++i) memcpy(r.u8 + i * 4, &v, 4);
    return r;
}

static inline __m128i _mm_loadu_si128(const __m128i* p) {
    __m128i r;
    memcpy(r.u8, p, 16);
    return r;
}

static inline __m128i _mm_loadl_epi64(const __m128i* p) {
    __m128i r;
    memset(r.u8, 0, 16);
    memcpy(r.u8, p, 8);
    return r;
}

static inline void _mm_storeu_si128(__m128i* p, __m128i a) {
    memcpy(p, a.u8, 16);
}

static inline void _mm_storel_epi64(__m128i* p, __m128i a) {
    memcpy(p, a.u8, 8);
}

static inline __m128 _mm_castsi128_ps(__m128i a) {
    __m128 r;
    memcpy(&r, &a, 16);
    return r;
}

static inline void _mm_storeh_pi(__m64* p, __m128 a) {
    memcpy(p, ((const uint8_t*)&a) + 8, 8);
}

static inline __m128i _mm_add_epi8(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 16; ++i) r.u8[i] = (uint8_t)(a.u8[i] + b.u8[i]);
    return r;
}

static inline __m128i _mm_sub_epi8(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 16; ++i) r.u8[i] = (uint8_t)(a.u8[i] - b.u8[i]);
    return r;
}

static inline __m128i _mm_and_si128(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 16; ++i) r.u8[i] = (uint8_t)(a.u8[i] & b.u8[i]);
    return r;
}

static inline __m128i _mm_xor_si128(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 16; ++i) r.u8[i] = (uint8_t)(a.u8[i] ^ b.u8[i]);
    return r;
}

static inline __m128i _mm_cmpeq_epi8(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 16; ++i) r.u8[i] = (a.u8[i] == b.u8[i]) ? 0xFF : 0x00;
    return r;
}

static inline __m128i _mm_max_epu8(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 16; ++i) r.u8[i] = a.u8[i] > b.u8[i] ? a.u8[i] : b.u8[i];
    return r;
}

static inline int _mm_movemask_epi8(__m128i a) {
    int mask = 0;
    for (int i = 0; i < 16; ++i) {
        if (a.u8[i] & 0x80) mask |= (1 << i);
    }
    return mask;
}

static inline __m128i _mm_unpacklo_epi8(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 8; ++i) {
        r.u8[2 * i] = a.u8[i];
        r.u8[2 * i + 1] = b.u8[i];
    }
    return r;
}

static inline __m128i _mm_unpackhi_epi8(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 8; ++i) {
        r.u8[2 * i] = a.u8[8 + i];
        r.u8[2 * i + 1] = b.u8[8 + i];
    }
    return r;
}

static inline __m128i _mm_srli_epi16(__m128i a, int imm) {
    __m128i r;
    for (int i = 0; i < 8; ++i) {
        uint16_t v;
        memcpy(&v, a.u8 + i * 2, 2);
        v = (imm >= 16) ? 0 : (uint16_t)(v >> imm);
        memcpy(r.u8 + i * 2, &v, 2);
    }
    return r;
}

static inline __m128i _mm_slli_si128(__m128i a, int imm) {
    __m128i r;
    memset(r.u8, 0, 16);
    if (imm >= 0 && imm < 16) {
        memcpy(r.u8 + imm, a.u8, 16 - imm);
    }
    return r;
}

static inline __m128i _mm_shuffle_epi32(__m128i a, int imm) {
    __m128i r;
    uint32_t src[4];
    memcpy(src, a.u8, 16);
    for (int i = 0; i < 4; ++i) {
        uint32_t v = src[(imm >> (i * 2)) & 3];
        memcpy(r.u8 + i * 4, &v, 4);
    }
    return r;
}

static inline __m128i _mm_cvtsi32_si128(int a) {
    __m128i r;
    memset(r.u8, 0, 16);
    uint32_t v = (uint32_t)a;
    memcpy(r.u8, &v, 4);
    return r;
}

static inline __m128i _mm_set1_epi16(short a) {
    __m128i r;
    uint16_t v = (uint16_t)a;
    for (int i = 0; i < 8; ++i) memcpy(r.u8 + i * 2, &v, 2);
    return r;
}

static inline __m128i _mm_set_epi16(
    short e7, short e6, short e5, short e4,
    short e3, short e2, short e1, short e0) {
    __m128i r;
    uint16_t vals[8] = {
        (uint16_t)e0, (uint16_t)e1, (uint16_t)e2, (uint16_t)e3,
        (uint16_t)e4, (uint16_t)e5, (uint16_t)e6, (uint16_t)e7
    };
    memcpy(r.u8, vals, 16);
    return r;
}

static inline __m128i _mm_add_epi16(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 8; ++i) {
        int16_t va, vb;
        memcpy(&va, a.u8 + i * 2, 2);
        memcpy(&vb, b.u8 + i * 2, 2);
        int16_t vr = (int16_t)(va + vb);
        memcpy(r.u8 + i * 2, &vr, 2);
    }
    return r;
}

static inline __m128i _mm_sub_epi16(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 8; ++i) {
        int16_t va, vb;
        memcpy(&va, a.u8 + i * 2, 2);
        memcpy(&vb, b.u8 + i * 2, 2);
        int16_t vr = (int16_t)(va - vb);
        memcpy(r.u8 + i * 2, &vr, 2);
    }
    return r;
}

static inline __m128i _mm_srai_epi16(__m128i a, int imm) {
    __m128i r;
    for (int i = 0; i < 8; ++i) {
        int16_t va;
        memcpy(&va, a.u8 + i * 2, 2);
        int16_t vr = (imm >= 16) ? (va < 0 ? -1 : 0) : (int16_t)(va >> imm);
        memcpy(r.u8 + i * 2, &vr, 2);
    }
    return r;
}

static inline __m128i _mm_cmpgt_epi16(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 8; ++i) {
        int16_t va, vb;
        memcpy(&va, a.u8 + i * 2, 2);
        memcpy(&vb, b.u8 + i * 2, 2);
        uint16_t vr = (va > vb) ? 0xFFFF : 0x0000;
        memcpy(r.u8 + i * 2, &vr, 2);
    }
    return r;
}

static inline __m128i _mm_unpacklo_epi16(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 4; ++i) {
        memcpy(r.u8 + (2 * i) * 2, a.u8 + i * 2, 2);
        memcpy(r.u8 + (2 * i + 1) * 2, b.u8 + i * 2, 2);
    }
    return r;
}

static inline __m128i _mm_packs_epi16(__m128i a, __m128i b) {
    __m128i r;
    for (int i = 0; i < 8; ++i) {
        int16_t v;
        memcpy(&v, a.u8 + i * 2, 2);
        int8_t c = v > 127 ? 127 : (v < -128 ? -128 : (int8_t)v);
        r.u8[i] = (uint8_t)c;
    }
    for (int i = 0; i < 8; ++i) {
        int16_t v;
        memcpy(&v, b.u8 + i * 2, 2);
        int8_t c = v > 127 ? 127 : (v < -128 ? -128 : (int8_t)v);
        r.u8[8 + i] = (uint8_t)c;
    }
    return r;
}
#endif
