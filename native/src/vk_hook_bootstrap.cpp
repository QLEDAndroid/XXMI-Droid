#include "../include/vk_hook_bootstrap.hpp"
#include "../include/xxmivk_format.hpp"

#include <atomic>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <unordered_map>
#include <vulkan/vulkan.h>

// Link against ByteDance ShadowHook on Android NDK (arm64-v8a, -Wl,-z,max-page-size=16384)
#ifdef __ANDROID__
#include <shadowhook.h>
#endif

struct DeviceDispatch {
    PFN_vkGetDeviceProcAddr      get_device_proc_addr = nullptr;
    PFN_vkCreateBuffer           create_buffer        = nullptr;
    PFN_vkCreateImage            create_image         = nullptr;
    PFN_vkCmdBindVertexBuffers   bind_vertex_buffers  = nullptr;
    PFN_vkCmdBindIndexBuffer     bind_index_buffer    = nullptr;
    PFN_vkCmdBindDescriptorSets  bind_descriptor_sets = nullptr;
    PFN_vkCmdDispatch            cmd_dispatch         = nullptr;
    PFN_vkCmdDrawIndexed         cmd_draw_indexed     = nullptr;
};

static PFN_vkGetInstanceProcAddr g_orig_gipa = nullptr;
static PFN_vkGetDeviceProcAddr   g_orig_gdpa = nullptr;
static std::mutex g_dispatch_mu;
static std::unordered_map<VkDevice, DeviceDispatch> g_device_dispatch;
static std::atomic<bool> g_hooks_active{false};
static std::atomic<uint64_t> g_gipa_hits{0};
static std::atomic<uint64_t> g_gdpa_hits{0};
static std::atomic<int> g_sh_init_errno{0};
static std::atomic<int> g_sh_gipa_errno{0};
static std::atomic<int> g_sh_gdpa_errno{0};
static char g_sh_err_msg[256] = "ok";

static VKAPI_ATTR void VKAPI_CALL xxmi_vkCmdDispatch(
    VkCommandBuffer cmd, uint32_t groupCountX, uint32_t groupCountY, uint32_t groupCountZ)
{
    // Phase 2: Intercept Unity GPU Compute Skinning (DRAW_TYPE == 1 + VertexLimitRaise)
    (void)cmd; (void)groupCountX; (void)groupCountY; (void)groupCountZ;
}

static VKAPI_ATTR void VKAPI_CALL xxmi_vkCmdDrawIndexed(
    VkCommandBuffer cmd, uint32_t indexCount, uint32_t instanceCount,
    uint32_t firstIndex, int32_t vertexOffset, uint32_t firstInstance)
{
    // Phase 1: Lookup active VkDevice + bound buffer/descriptor hashes for `cmd`,
    // evaluate .xxmivk 8-byte bytecode rules, apply overrides or skip draw.
    (void)cmd; (void)indexCount; (void)instanceCount;
    (void)firstIndex; (void)vertexOffset; (void)firstInstance;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL xxmi_vkGetDeviceProcAddr(
    VkDevice device, const char* pName)
{
#ifdef __ANDROID__
    SHADOWHOOK_STACK_SCOPE();
#endif
    g_gdpa_hits.fetch_add(1, std::memory_order_relaxed);
    PFN_vkVoidFunction real_fn = g_orig_gdpa(device, pName);
    if (!real_fn || !pName) return real_fn;

    if (std::strcmp(pName, "vkCmdDrawIndexed") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].cmd_draw_indexed =
            reinterpret_cast<PFN_vkCmdDrawIndexed>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkCmdDrawIndexed);
    }
    if (std::strcmp(pName, "vkCmdDispatch") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].cmd_dispatch =
            reinterpret_cast<PFN_vkCmdDispatch>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkCmdDispatch);
    }
    return real_fn;
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL xxmi_vkGetInstanceProcAddr(
    VkInstance instance, const char* pName)
{
#ifdef __ANDROID__
    SHADOWHOOK_STACK_SCOPE();
#endif
    g_gipa_hits.fetch_add(1, std::memory_order_relaxed);
    PFN_vkVoidFunction real_fn = g_orig_gipa(instance, pName);
    if (!real_fn || !pName) return real_fn;

    if (std::strcmp(pName, "vkGetDeviceProcAddr") == 0) {
        g_orig_gdpa = reinterpret_cast<PFN_vkGetDeviceProcAddr>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkGetDeviceProcAddr);
    }
    return real_fn;
}

extern "C" bool init_vulkan_preinit_hooks() {
    if (g_hooks_active.load(std::memory_order_relaxed)) {
        return true;
    }
    void* vk_lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_GLOBAL);
    if (!vk_lib) {
        std::snprintf(g_sh_err_msg, sizeof(g_sh_err_msg), "dlopen(libvulkan.so) failed: %s", dlerror());
        return false;
    }

#ifdef __ANDROID__
    const int init_rc = shadowhook_init(SHADOWHOOK_MODE_SHARED, false);
    const int init_err = (init_rc == 0) ? 0 : shadowhook_get_init_errno();
    g_sh_init_errno.store(init_err, std::memory_order_relaxed);

    void* gipa_addr = dlsym(vk_lib, "vkGetInstanceProcAddr");
    void* gdpa_addr = dlsym(vk_lib, "vkGetDeviceProcAddr");

    void* stub_i = nullptr;
    if (gipa_addr != nullptr) {
        stub_i = shadowhook_hook_func_addr(
            gipa_addr,
            reinterpret_cast<void*>(&xxmi_vkGetInstanceProcAddr),
            reinterpret_cast<void**>(&g_orig_gipa));
    }
    if (stub_i == nullptr) {
        stub_i = shadowhook_hook_sym_name(
            "libvulkan.so", "vkGetInstanceProcAddr",
            reinterpret_cast<void*>(&xxmi_vkGetInstanceProcAddr),
            reinterpret_cast<void**>(&g_orig_gipa));
    }
    const int gipa_err = (stub_i != nullptr) ? 0 : shadowhook_get_errno();
    g_sh_gipa_errno.store(gipa_err, std::memory_order_relaxed);

    void* stub_d = nullptr;
    if (gdpa_addr != nullptr) {
        stub_d = shadowhook_hook_func_addr(
            gdpa_addr,
            reinterpret_cast<void*>(&xxmi_vkGetDeviceProcAddr),
            reinterpret_cast<void**>(&g_orig_gdpa));
    }
    if (stub_d == nullptr) {
        stub_d = shadowhook_hook_sym_name(
            "libvulkan.so", "vkGetDeviceProcAddr",
            reinterpret_cast<void*>(&xxmi_vkGetDeviceProcAddr),
            reinterpret_cast<void**>(&g_orig_gdpa));
    }
    const int gdpa_err = (stub_d != nullptr) ? 0 : shadowhook_get_errno();
    g_sh_gdpa_errno.store(gdpa_err, std::memory_order_relaxed);

    const bool ok = (stub_i != nullptr);
    g_hooks_active.store(ok, std::memory_order_relaxed);

    if (!ok || gdpa_err != 0 || init_err != 0) {
        std::snprintf(
            g_sh_err_msg, sizeof(g_sh_err_msg),
            "init=%d(%s) gipa=%d(%s) gdpa=%d(%s)",
            init_err, shadowhook_to_errmsg(init_err),
            gipa_err, shadowhook_to_errmsg(gipa_err),
            gdpa_err, shadowhook_to_errmsg(gdpa_err));
    } else {
        std::snprintf(g_sh_err_msg, sizeof(g_sh_err_msg), "ok");
    }
    return ok;
#else
    g_hooks_active.store(true, std::memory_order_relaxed);
    return true;
#endif
}

extern "C" bool are_vulkan_hooks_active() {
    return g_hooks_active.load(std::memory_order_relaxed);
}

extern "C" uint64_t get_gipa_hits() {
    return g_gipa_hits.load(std::memory_order_relaxed);
}

extern "C" uint64_t get_gdpa_hits() {
    return g_gdpa_hits.load(std::memory_order_relaxed);
}

extern "C" int get_sh_init_errno() {
    return g_sh_init_errno.load(std::memory_order_relaxed);
}

extern "C" int get_sh_gipa_errno() {
    return g_sh_gipa_errno.load(std::memory_order_relaxed);
}

extern "C" int get_sh_gdpa_errno() {
    return g_sh_gdpa_errno.load(std::memory_order_relaxed);
}

extern "C" const char* get_sh_err_msg() {
    return g_sh_err_msg;
}
