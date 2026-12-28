#include "../include/xxmi_ipc.hpp"

#include <algorithm>
#include <cerrno>
#include <cstring>
#include <mutex>
#include <poll.h>
#include <sstream>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <vector>

namespace {

std::mutex g_clients_mu;
std::vector<int> g_active_clients;

void register_client(int fd) {
    std::lock_guard<std::mutex> lock(g_clients_mu);
    g_active_clients.push_back(fd);
}

void unregister_client(int fd) {
    std::lock_guard<std::mutex> lock(g_clients_mu);
    g_active_clients.erase(
        std::remove(g_active_clients.begin(), g_active_clients.end(), fd),
        g_active_clients.end());
}

bool read_exact(int fd, void* dst, size_t len, const std::atomic<bool>& running) {
    auto* p = static_cast<uint8_t*>(dst);
    size_t got = 0;
    while (got < len && running.load(std::memory_order_relaxed)) {
        pollfd pfd{fd, POLLIN, 0};
        const int pr = ::poll(&pfd, 1, 250);
        if (pr == 0) continue;
        if (pr < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        const ssize_t n = ::recv(fd, p + got, len - got, 0);
        if (n <= 0) {
            if (n < 0 && errno == EINTR) continue;
            return false;
        }
        got += static_cast<size_t>(n);
    }
    return got == len;
}

bool write_packet(int fd, IpcMsgType type, const void* payload, uint32_t len) {
    XxmiIpcHeader hdr{XXMI_IPC_MAGIC, XXMI_IPC_VERSION, static_cast<uint16_t>(type), len};
    std::vector<uint8_t> buf(sizeof(hdr) + len);
    std::memcpy(buf.data(), &hdr, sizeof(hdr));
    if (len > 0 && payload != nullptr) {
        std::memcpy(buf.data() + sizeof(hdr), payload, len);
    }
    size_t sent = 0;
    while (sent < buf.size()) {
        const ssize_t n = ::send(fd, buf.data() + sent, buf.size() - sent, MSG_NOSIGNAL);
        if (n <= 0) {
            if (n < 0 && errno == EINTR) continue;
            return false;
        }
        sent += static_cast<size_t>(n);
    }
    return true;
}

bool write_json(int fd, IpcMsgType type, const std::string& json) {
    return write_packet(fd, type, json.data(), static_cast<uint32_t>(json.size()));
}

} // namespace

std::string IpcServer::socket_name_for_uid(uint32_t uid) {
    return "xxmi_droid_ipc_" + std::to_string(uid);
}

IpcServer::~IpcServer() {
    stop();
}

bool IpcServer::start(XxmiRuntime* runtime, const std::string& manifest_path, bool hooks_ok) {
    if (running_.load(std::memory_order_relaxed)) {
        return true;
    }
    runtime_ = runtime;
    manifest_path_ = manifest_path;
    hooks_ok_ = hooks_ok;

    int fd = ::socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return false;

    const std::string name = socket_name_for_uid(static_cast<uint32_t>(::getuid()));
    sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    addr.sun_path[0] = '\0'; // abstract namespace
    const size_t copy_len = std::min(name.size(), sizeof(addr.sun_path) - 2);
    std::memcpy(addr.sun_path + 1, name.data(), copy_len);
    const socklen_t addr_len = static_cast<socklen_t>(
        offsetof(sockaddr_un, sun_path) + 1 + copy_len);

    if (::bind(fd, reinterpret_cast<sockaddr*>(&addr), addr_len) != 0) {
        ::close(fd);
        return false;
    }
    if (::listen(fd, 8) != 0) {
        ::close(fd);
        return false;
    }

    listen_fd_ = fd;
    running_.store(true, std::memory_order_relaxed);
    worker_ = std::thread(&IpcServer::server_loop, this);
    return true;
}

void IpcServer::stop() {
    running_.store(false, std::memory_order_relaxed);
    if (listen_fd_ >= 0) {
        ::shutdown(listen_fd_, SHUT_RDWR);
        ::close(listen_fd_);
        listen_fd_ = -1;
    }
    {
        std::lock_guard<std::mutex> lock(g_clients_mu);
        for (int cfd : g_active_clients) {
            ::shutdown(cfd, SHUT_RDWR);
        }
    }
    if (worker_.joinable()) {
        worker_.join();
    }
}

void IpcServer::server_loop() {
    while (running_.load(std::memory_order_relaxed)) {
        pollfd pfd{listen_fd_, POLLIN, 0};
        const int pr = ::poll(&pfd, 1, 250);
        if (pr <= 0) continue;

        int client_fd = ::accept(listen_fd_, nullptr, nullptr);
        if (client_fd < 0) continue;

        ucred cred{};
        socklen_t cred_len = sizeof(cred);
        const int64_t allowed_launcher_uid = (runtime_ != nullptr) ? runtime_->launcher_uid() : -1;
        const bool uid_ok =
            (::getsockopt(client_fd, SOL_SOCKET, SO_PEERCRED, &cred, &cred_len) == 0) &&
            (cred.uid == ::getuid() ||
             (allowed_launcher_uid >= 0 &&
              static_cast<int64_t>(cred.uid) == allowed_launcher_uid));
        if (!uid_ok) {
            ::close(client_fd);
            continue;
        }
        register_client(client_fd);
        std::thread([this, client_fd]() {
            handle_client(client_fd);
            unregister_client(client_fd);
            ::close(client_fd);
        }).detach();
    }
}

void IpcServer::handle_client(int client_fd) {
    while (running_.load(std::memory_order_relaxed)) {
        XxmiIpcHeader hdr{};
        if (!read_exact(client_fd, &hdr, sizeof(hdr), running_)) break;
        if (hdr.magic != XXMI_IPC_MAGIC || hdr.version != XXMI_IPC_VERSION ||
            hdr.payload_len > XXMI_IPC_MAX_PAYLOAD) {
            write_json(client_fd, IpcMsgType::ERROR,
                       "{\"code\":\"BAD_HEADER\",\"message\":\"invalid magic or length\"}");
            break;
        }

        std::vector<uint8_t> payload(hdr.payload_len);
        if (hdr.payload_len > 0 && !read_exact(client_fd, payload.data(), hdr.payload_len, running_)) {
            break;
        }

        const auto msg = static_cast<IpcMsgType>(hdr.msg_type);
        if (msg == IpcMsgType::HELLO) {
            const RuntimeStats st = runtime_->get_stats();
            std::ostringstream oss;
            oss << "{\"pid\":" << ::getpid()
                << ",\"bundles\":" << st.loaded_bundles
                << ",\"rules\":" << st.total_rules
                << ",\"vars\":" << st.total_vars
                << ",\"hooks_ok\":" << (hooks_ok_ ? "true" : "false") << "}";
            write_json(client_fd, IpcMsgType::HELLO_ACK, oss.str());
        } else if (msg == IpcMsgType::SET_VAR) {
            if (payload.size() == sizeof(SetVarPayload)) {
                SetVarPayload sv{};
                std::memcpy(&sv, payload.data(), sizeof(sv));
                runtime_->set_var(sv.bundle_idx, sv.var_id, sv.value);
            }
        } else if (msg == IpcMsgType::GET_VARS) {
            write_json(client_fd, IpcMsgType::VARS_SNAPSHOT, runtime_->get_vars_json());
        } else if (msg == IpcMsgType::RELOAD_MANIFEST) {
            std::vector<std::string> warnings;
            const bool ok = runtime_->load_manifest(manifest_path_, warnings);
            const RuntimeStats st = runtime_->get_stats();
            std::ostringstream oss;
            oss << "{\"ok\":" << (ok ? "true" : "false")
                << ",\"loaded\":" << st.loaded_bundles
                << ",\"warnings\":[";
            for (size_t i = 0; i < warnings.size(); ++i) {
                if (i > 0) oss << ",";
                oss << "\"" << warnings[i] << "\"";
            }
            oss << "]}";
            write_json(client_fd, IpcMsgType::RELOAD_RESULT, oss.str());
        } else if (msg == IpcMsgType::STATS_TICK) {
            const RuntimeStats st = runtime_->get_stats();
            StatsTickPayload tick{
                6000, 0,
                static_cast<uint32_t>(st.draws_matched),
                0, 0, st.loaded_bundles
            };
            write_packet(client_fd, IpcMsgType::STATS_TICK, &tick, sizeof(tick));
        }
    }
}
