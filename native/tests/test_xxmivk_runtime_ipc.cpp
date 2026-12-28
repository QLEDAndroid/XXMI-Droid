#include "../include/xxmi_ipc.hpp"
#include "../include/xxmivk_runtime.hpp"

#include <cassert>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <string>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <vector>

static_assert(sizeof(XxmiIpcHeader) == 12);
static_assert(sizeof(SetVarPayload) == 8);
static_assert(sizeof(StatsTickPayload) == 24);

int main(int argc, char** argv) {
    if (argc < 2) {
        std::fprintf(stderr, "Usage: %s <bundle.xxmivk>\n", argv[0]);
        return 2;
    }

    const std::string bundle_path = argv[1];
    const size_t slash = bundle_path.find_last_of('/');
    const std::string dir = (slash == std::string::npos) ? "." : bundle_path.substr(0, slash);
    const std::string manifest_path = dir + "/active_manifest.json";

    std::string escaped_bundle_path;
    escaped_bundle_path.reserve(bundle_path.size() + 8);
    for (char c : bundle_path) {
        if (c == '/') escaped_bundle_path += "\\/";
        else escaped_bundle_path.push_back(c);
    }

    {
        std::ofstream ofs(manifest_path);
        assert(ofs.is_open());
        ofs << "{\n"
            << "  \"schema_version\": 1,\n"
            << "  \"package_name\": \"com.xxmidroid.vktest\",\n"
            << "  \"enabled\": true,\n"
            << "  \"launcher_uid\": 10255,\n"
            << "  \"enabled_bundles\": [\n"
            << "    {\"mod_id\": \"test_mod\", \"path\": \"" << escaped_bundle_path << "\", \"priority\": 0}\n"
            << "  ]\n"
            << "}\n";
    }

    XxmiRuntime runtime;
    std::vector<std::string> warnings;
    assert(runtime.load_manifest(manifest_path, warnings));
    assert(warnings.empty());
    assert(runtime.launcher_uid() == 10255);

    const RuntimeStats st = runtime.get_stats();
    assert(st.loaded_bundles == 1);
    assert(st.total_rules == 3);
    assert(st.total_vars == 1);

    float val = -1.0f;
    assert(runtime.get_var(0, 0, val));
    assert(std::fabs(val - 0.0f) < 1e-5f);
    assert(runtime.set_var(0, 0, 1.0f));
    assert(runtime.get_var(0, 0, val));
    assert(std::fabs(val - 1.0f) < 1e-5f);

    // Verify evaluate_draw() bytecode VM execution
    const DrawEvalResult eval_skip = runtime.evaluate_draw(0x0d02423aULL, 6, 0);
    assert(eval_skip.matched);
    assert(eval_skip.skip_draw);

    const DrawEvalResult eval_draw = runtime.evaluate_draw(0x130fe8a9ULL, 6, 0);
    assert(eval_draw.matched);
    assert(!eval_draw.skip_draw);
    assert(eval_draw.override_ib_asset == 3);
    assert(eval_draw.override_tex_asset[3] == 4);

    const RuntimeStats st_after = runtime.get_stats();
    assert(st_after.draws_seen == 2);
    assert(st_after.draws_matched == 2);
    assert(st_after.draws_skipped == 1);

    // Test abstract Unix socket IPC server roundtrip (and startIpc=false non-binding state)
    IpcServer server;
    assert(!server.is_running());
    assert(server.start(&runtime, manifest_path, true));
    assert(server.is_running());

    int sock = ::socket(AF_UNIX, SOCK_STREAM, 0);
    assert(sock >= 0);

    const std::string sname = IpcServer::socket_name_for_uid(static_cast<uint32_t>(::getuid()));
    sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    addr.sun_path[0] = '\0';
    std::memcpy(addr.sun_path + 1, sname.data(), sname.size());
    const socklen_t alen = static_cast<socklen_t>(offsetof(sockaddr_un, sun_path) + 1 + sname.size());
    assert(::connect(sock, reinterpret_cast<sockaddr*>(&addr), alen) == 0);

    // Send HELLO
    const char hello_json[] = "{\"client\":\"test\",\"proto\":1}";
    XxmiIpcHeader hello_hdr{
        XXMI_IPC_MAGIC, XXMI_IPC_VERSION,
        static_cast<uint16_t>(IpcMsgType::HELLO),
        static_cast<uint32_t>(sizeof(hello_json) - 1)
    };
    assert(::send(sock, &hello_hdr, sizeof(hello_hdr), 0) == sizeof(hello_hdr));
    assert(::send(sock, hello_json, sizeof(hello_json) - 1, 0) == sizeof(hello_json) - 1);

    XxmiIpcHeader ack_hdr{};
    assert(::recv(sock, &ack_hdr, sizeof(ack_hdr), MSG_WAITALL) == sizeof(ack_hdr));
    assert(ack_hdr.magic == XXMI_IPC_MAGIC);
    assert(ack_hdr.msg_type == static_cast<uint16_t>(IpcMsgType::HELLO_ACK));
    std::string ack_body(ack_hdr.payload_len, '\0');
    assert(::recv(sock, ack_body.data(), ack_body.size(), MSG_WAITALL) == static_cast<ssize_t>(ack_body.size()));
    assert(ack_body.find("\"hooks_ok\":true") != std::string::npos);

    // Send 8B SET_VAR (bundle 0, var 0 -> 2.0f)
    XxmiIpcHeader sv_hdr{
        XXMI_IPC_MAGIC, XXMI_IPC_VERSION,
        static_cast<uint16_t>(IpcMsgType::SET_VAR),
        sizeof(SetVarPayload)
    };
    SetVarPayload sv_pay{0, 0, 2.0f};
    assert(::send(sock, &sv_hdr, sizeof(sv_hdr), 0) == sizeof(sv_hdr));
    assert(::send(sock, &sv_pay, sizeof(sv_pay), 0) == sizeof(sv_pay));

    // Request GET_VARS to verify SET_VAR applied
    XxmiIpcHeader gv_hdr{
        XXMI_IPC_MAGIC, XXMI_IPC_VERSION,
        static_cast<uint16_t>(IpcMsgType::GET_VARS),
        0
    };
    assert(::send(sock, &gv_hdr, sizeof(gv_hdr), 0) == sizeof(gv_hdr));

    XxmiIpcHeader snap_hdr{};
    assert(::recv(sock, &snap_hdr, sizeof(snap_hdr), MSG_WAITALL) == sizeof(snap_hdr));
    assert(snap_hdr.msg_type == static_cast<uint16_t>(IpcMsgType::VARS_SNAPSHOT));
    std::string snap_body(snap_hdr.payload_len, '\0');
    assert(::recv(sock, snap_body.data(), snap_body.size(), MSG_WAITALL) == static_cast<ssize_t>(snap_body.size()));
    assert(snap_body.find("\"$active\"") != std::string::npos);
    assert(snap_body.find("\"val\":2") != std::string::npos);

    // Concurrent client #2 must receive HELLO_ACK while client #1 (sock) stays open
    int sock2 = ::socket(AF_UNIX, SOCK_STREAM, 0);
    assert(sock2 >= 0);
    assert(::connect(sock2, reinterpret_cast<sockaddr*>(&addr), alen) == 0);
    assert(::send(sock2, &hello_hdr, sizeof(hello_hdr), 0) == sizeof(hello_hdr));
    assert(::send(sock2, hello_json, sizeof(hello_json) - 1, 0) == sizeof(hello_json) - 1);

    XxmiIpcHeader ack2_hdr{};
    assert(::recv(sock2, &ack2_hdr, sizeof(ack2_hdr), MSG_WAITALL) == sizeof(ack2_hdr));
    assert(ack2_hdr.magic == XXMI_IPC_MAGIC);
    assert(ack2_hdr.msg_type == static_cast<uint16_t>(IpcMsgType::HELLO_ACK));
    std::string ack2_body(ack2_hdr.payload_len, '\0');
    assert(::recv(sock2, ack2_body.data(), ack2_body.size(), MSG_WAITALL) == static_cast<ssize_t>(ack2_body.size()));
    assert(ack2_body.find("\"hooks_ok\":true") != std::string::npos);

    ::close(sock2);
    ::close(sock);
    server.stop();

    std::printf("OK: C++20 XxmiRuntime + XxmiIpcHeader + IPC roundtrip verified\n");
    return 0;
}
