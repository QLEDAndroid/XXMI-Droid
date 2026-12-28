#pragma once

#include "xxmivk_runtime.hpp"

#include <atomic>
#include <cstdint>
#include <string>
#include <thread>

constexpr uint32_t XXMI_IPC_MAGIC   = 0x494D5858u; // "XXMI" little-endian
constexpr uint16_t XXMI_IPC_VERSION = 1;
constexpr uint32_t XXMI_IPC_MAX_PAYLOAD = 65536u;

enum class IpcMsgType : uint16_t {
    HELLO                  = 0x0001,
    HELLO_ACK              = 0x0002,
    SET_VAR                = 0x0010,
    GET_VARS               = 0x0011,
    VARS_SNAPSHOT          = 0x0012,
    RELOAD_MANIFEST        = 0x0020,
    RELOAD_RESULT          = 0x0021,
    CMD_CAPTURE_NEXT_FRAME = 0x0030,
    CAPTURE_DONE           = 0x0031,
    STATS_TICK             = 0x0040,
    ERROR                  = 0x00FF,
};

struct alignas(4) XxmiIpcHeader {
    uint32_t magic;
    uint16_t version;
    uint16_t msg_type;
    uint32_t payload_len;
};
static_assert(sizeof(XxmiIpcHeader) == 12);

struct alignas(4) SetVarPayload {
    uint16_t bundle_idx;
    uint16_t var_id;
    float    value;
};
static_assert(sizeof(SetVarPayload) == 8);

struct alignas(4) StatsTickPayload {
    uint32_t fps_x100;
    uint32_t hook_us;
    uint32_t matched_draws;
    uint32_t swapped_tex;
    uint32_t swapped_vb;
    uint32_t active_bundles;
};
static_assert(sizeof(StatsTickPayload) == 24);

class IpcServer {
public:
    IpcServer() = default;
    ~IpcServer();

    IpcServer(const IpcServer&) = delete;
    IpcServer& operator=(const IpcServer&) = delete;

    bool start(XxmiRuntime* runtime, const std::string& manifest_path, bool hooks_ok);
    void stop();
    bool is_running() const { return running_.load(std::memory_order_relaxed); }

    static std::string socket_name_for_uid(uint32_t uid);

private:
    void server_loop();
    void handle_client(int client_fd);

    XxmiRuntime* runtime_ = nullptr;
    std::string manifest_path_;
    bool hooks_ok_ = false;
    int listen_fd_ = -1;
    std::atomic<bool> running_{false};
    std::thread worker_;
};
