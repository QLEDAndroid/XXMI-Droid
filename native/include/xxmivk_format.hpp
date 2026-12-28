#pragma once
#include <cstdint>

constexpr uint32_t XXMIVK_MAGIC   = 0x4B564D58u; // "XMVK" little-endian
constexpr uint16_t XXMIVK_VERSION = 1;

enum class AssetType : uint8_t {
    VertexBuffer = 1,
    IndexBuffer  = 2,
    TextureDds   = 3,
    TextureImg   = 4,
    ShaderSpv    = 5,
};

enum class MatchTarget : uint8_t {
    VertexBuffer     = 1,
    IndexBuffer      = 2,
    Texture          = 3,
    Shader           = 4,
    VertexLimitRaise = 5,
};

enum class OpCode : uint8_t {
    NOP              = 0x00,
    CMP_VAR_EQ       = 0x10,
    JMP_IF_FALSE     = 0x12,
    JMP              = 0x13,
    SET_VAR          = 0x14,
    CMP_DRAW_TYPE    = 0x15,
    BIND_VB          = 0x20,
    BIND_IB          = 0x21,
    BIND_RAW_TEX     = 0x22,
    STAGE_SEM_TEX    = 0x24,
    APPLY_SEM_TEX    = 0x25,
    RESIZE_BUFFER    = 0x26,
    CHECK_IB_OV      = 0x27,
    SKIP_DRAW        = 0x30,
    DRAW_INDEXED     = 0x31,
    DRAW_OR_DISPATCH = 0x32,
};

struct alignas(8) XxmiVkHeader {
    uint32_t magic;
    uint16_t version;
    uint16_t flags;
    uint64_t game_id_hash;
    uint64_t payload_checksum;
    uint32_t asset_count;
    uint32_t var_count;
    uint32_t rule_count;
    uint32_t inst_count;
    uint32_t asset_table_offset;
    uint32_t var_table_offset;
    uint32_t rule_table_offset;
    uint32_t bytecode_offset;
    uint32_t string_table_offset;
    uint32_t payload_offset;
};
static_assert(sizeof(XxmiVkHeader) == 64);

struct alignas(8) AssetEntry {
    uint32_t  asset_id;
    AssetType type;
    uint8_t   mip_levels;
    uint16_t  vk_binding_hint;
    uint32_t  vk_format;
    uint32_t  width_or_stride;
    uint32_t  height_or_count;
    uint32_t  data_offset;
    uint32_t  data_size;
    uint32_t  name_offset;
    uint32_t  reserved[4];
};
static_assert(sizeof(AssetEntry) == 48);

struct alignas(8) VarEntry {
    uint16_t var_id;
    uint16_t flags;
    uint32_t name_offset;
    float    init_value;
    float    min_value;
    float    max_value;
    float    step_value;
};
static_assert(sizeof(VarEntry) == 24);

struct alignas(8) RuleEntry {
    uint64_t    match_hash;
    MatchTarget target;
    uint8_t     priority;
    uint16_t    reserved;
    int32_t     match_first_index;
    int32_t     match_index_count;
    int32_t     match_vertex_count;
    uint32_t    bytecode_start;
    uint32_t    bytecode_len;
    uint32_t    pad0;
    uint32_t    pad1;
};
static_assert(sizeof(RuleEntry) == 40);

struct Instruction {
    OpCode   op;
    uint8_t  flags;
    uint16_t arg0;
    uint32_t arg1;
};
static_assert(sizeof(Instruction) == 8);
