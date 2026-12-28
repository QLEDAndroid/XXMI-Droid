#include "../include/vk_hook_bootstrap.hpp"
#include "../include/xxmivk_format.hpp"
#include "../include/xxmivk_runtime.hpp"

#include <algorithm>
#include <atomic>
#include <cstring>
#include <dlfcn.h>
#include <mutex>
#include <unordered_map>
#include <vulkan/vulkan.h>

// Link against ByteDance ShadowHook on Android NDK (arm64-v8a, -Wl,-z,max-page-size=16384)
#ifdef __ANDROID__
#include <android/log.h>
#include <shadowhook.h>
#define XXMI_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "XXMI_VK", __VA_ARGS__)
#else
#define XXMI_LOGI(...) ((void)0)
#endif

struct DeviceDispatch {
    PFN_vkGetDeviceProcAddr      get_device_proc_addr = nullptr;
    PFN_vkCreateBuffer           create_buffer        = nullptr;
    PFN_vkDestroyBuffer          destroy_buffer       = nullptr;
    PFN_vkCreateImage            create_image         = nullptr;
    PFN_vkDestroyImage           destroy_image        = nullptr;
    PFN_vkFreeCommandBuffers     free_command_buffers = nullptr;
    PFN_vkResetCommandBuffer     reset_command_buffer = nullptr;
    PFN_vkCmdBindVertexBuffers   bind_vertex_buffers  = nullptr;
    PFN_vkCmdBindIndexBuffer     bind_index_buffer    = nullptr;
    PFN_vkCmdBindDescriptorSets  bind_descriptor_sets = nullptr;
    PFN_vkCmdDispatch            cmd_dispatch         = nullptr;
    PFN_vkCmdDrawIndexed         cmd_draw_indexed     = nullptr;
};

struct CmdBindState {
    VkDevice        device = VK_NULL_HANDLE;
    VkBuffer        bound_vbs[4] = {VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE};
    VkBuffer        bound_ib = VK_NULL_HANDLE;
    VkDescriptorSet bound_ds[4] = {VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE, VK_NULL_HANDLE};
};

static PFN_vkGetInstanceProcAddr g_orig_gipa = nullptr;
static PFN_vkGetDeviceProcAddr   g_orig_gdpa = nullptr;
static std::mutex g_dispatch_mu;
static std::unordered_map<VkDevice, DeviceDispatch> g_device_dispatch;
static std::unordered_map<VkCommandBuffer, CmdBindState> g_cmd_state;
static std::unordered_map<VkBuffer, uint64_t> g_buffer_hashes;
static std::atomic<XxmiRuntime*> g_runtime_ptr{nullptr};

static std::atomic<bool> g_hooks_active{false};
static std::atomic<uint64_t> g_gipa_hits{0};
static std::atomic<uint64_t> g_gdpa_hits{0};
static std::atomic<int> g_sh_init_errno{0};
static std::atomic<int> g_sh_gipa_errno{0};
static std::atomic<int> g_sh_gdpa_errno{0};
static char g_sh_err_msg[256] = "ok";

void set_vulkan_runtime(XxmiRuntime* rt) {
    g_runtime_ptr.store(rt, std::memory_order_release);
}

static DeviceDispatch get_device_dispatch_copy(VkDevice device) {
    std::lock_guard<std::mutex> lock(g_dispatch_mu);
    auto it = g_device_dispatch.find(device);
    if (it != g_device_dispatch.end()) return it->second;
    if (!g_device_dispatch.empty()) return g_device_dispatch.begin()->second;
    return DeviceDispatch{};
}

static DeviceDispatch get_cmd_dispatch_copy(VkCommandBuffer cmd, CmdBindState& out_state) {
    std::lock_guard<std::mutex> lock(g_dispatch_mu);
    auto cit = g_cmd_state.find(cmd);
    if (cit != g_cmd_state.end()) {
        out_state = cit->second;
        auto dit = g_device_dispatch.find(cit->second.device);
        if (dit != g_device_dispatch.end()) return dit->second;
    }
    if (!g_device_dispatch.empty()) return g_device_dispatch.begin()->second;
    return DeviceDispatch{};
}

static VKAPI_ATTR VkResult VKAPI_CALL xxmi_vkCreateBuffer(
    VkDevice device,
    const VkBufferCreateInfo* pCreateInfo,
    const VkAllocationCallbacks* pAllocator,
    VkBuffer* pBuffer)
{
    const DeviceDispatch dd = get_device_dispatch_copy(device);
    if (!dd.create_buffer) return VK_ERROR_INITIALIZATION_FAILED;
    const VkResult rc = dd.create_buffer(device, pCreateInfo, pAllocator, pBuffer);
    if (rc == VK_SUCCESS && pBuffer && *pBuffer != VK_NULL_HANDLE && pCreateInfo) {
        const uint64_t sig = (static_cast<uint64_t>(pCreateInfo->size) << 16) ^
                             static_cast<uint64_t>(pCreateInfo->usage);
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_buffer_hashes[*pBuffer] = sig;
    }
    return rc;
}

static VKAPI_ATTR void VKAPI_CALL xxmi_vkDestroyBuffer(
    VkDevice device,
    VkBuffer buffer,
    const VkAllocationCallbacks* pAllocator)
{
    DeviceDispatch dd{};
    {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        if (buffer != VK_NULL_HANDLE) {
            g_buffer_hashes.erase(buffer);
        }
        auto it = g_device_dispatch.find(device);
        if (it != g_device_dispatch.end()) dd = it->second;
        else if (!g_device_dispatch.empty()) dd = g_device_dispatch.begin()->second;
    }
    if (dd.destroy_buffer) {
        dd.destroy_buffer(device, buffer, pAllocator);
    }
}

static VKAPI_ATTR void VKAPI_CALL xxmi_vkFreeCommandBuffers(
    VkDevice device,
    VkCommandPool commandPool,
    uint32_t commandBufferCount,
    const VkCommandBuffer* pCommandBuffers)
{
    DeviceDispatch dd{};
    {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        if (pCommandBuffers) {
            for (uint32_t i = 0; i < commandBufferCount; ++i) {
                if (pCommandBuffers[i] != VK_NULL_HANDLE) {
                    g_cmd_state.erase(pCommandBuffers[i]);
                }
            }
        }
        auto it = g_device_dispatch.find(device);
        if (it != g_device_dispatch.end()) dd = it->second;
        else if (!g_device_dispatch.empty()) dd = g_device_dispatch.begin()->second;
    }
    if (dd.free_command_buffers) {
        dd.free_command_buffers(device, commandPool, commandBufferCount, pCommandBuffers);
    }
}

static VKAPI_ATTR VkResult VKAPI_CALL xxmi_vkResetCommandBuffer(
    VkCommandBuffer commandBuffer,
    VkCommandBufferResetFlags flags)
{
    DeviceDispatch dd{};
    {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        auto cit = g_cmd_state.find(commandBuffer);
        if (cit != g_cmd_state.end()) {
            auto dit = g_device_dispatch.find(cit->second.device);
            if (dit != g_device_dispatch.end()) dd = dit->second;
            g_cmd_state.erase(cit);
        }
        if (dd.reset_command_buffer == nullptr && !g_device_dispatch.empty()) {
            dd = g_device_dispatch.begin()->second;
        }
    }
    if (!dd.reset_command_buffer) return VK_ERROR_INITIALIZATION_FAILED;
    return dd.reset_command_buffer(commandBuffer, flags);
}

static VKAPI_ATTR VkResult VKAPI_CALL xxmi_vkCreateImage(
    VkDevice device,
    const VkImageCreateInfo* pCreateInfo,
    const VkAllocationCallbacks* pAllocator,
    VkImage* pImage)
{
    const DeviceDispatch dd = get_device_dispatch_copy(device);
    if (!dd.create_image) return VK_ERROR_INITIALIZATION_FAILED;
    return dd.create_image(device, pCreateInfo, pAllocator, pImage);
}

static VKAPI_ATTR void VKAPI_CALL xxmi_vkDestroyImage(
    VkDevice device,
    VkImage image,
    const VkAllocationCallbacks* pAllocator)
{
    const DeviceDispatch dd = get_device_dispatch_copy(device);
    if (dd.destroy_image) {
        dd.destroy_image(device, image, pAllocator);
    }
}

static VKAPI_ATTR void VKAPI_CALL xxmi_vkCmdBindVertexBuffers(
    VkCommandBuffer commandBuffer,
    uint32_t firstBinding,
    uint32_t bindingCount,
    const VkBuffer* pBuffers,
    const VkDeviceSize* pOffsets)
{
    DeviceDispatch dd{};
    {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        CmdBindState& st = g_cmd_state[commandBuffer];
        if (st.device == VK_NULL_HANDLE && !g_device_dispatch.empty()) {
            st.device = g_device_dispatch.begin()->first;
        }
        if (pBuffers) {
            for (uint32_t i = 0; i < bindingCount; ++i) {
                const uint32_t slot = firstBinding + i;
                if (slot < 4u) st.bound_vbs[slot] = pBuffers[i];
            }
        }
        auto dit = g_device_dispatch.find(st.device);
        if (dit != g_device_dispatch.end()) dd = dit->second;
        else if (!g_device_dispatch.empty()) dd = g_device_dispatch.begin()->second;
    }
    if (dd.bind_vertex_buffers) {
        dd.bind_vertex_buffers(commandBuffer, firstBinding, bindingCount, pBuffers, pOffsets);
    }
}

static VKAPI_ATTR void VKAPI_CALL xxmi_vkCmdBindIndexBuffer(
    VkCommandBuffer commandBuffer,
    VkBuffer buffer,
    VkDeviceSize offset,
    VkIndexType indexType)
{
    DeviceDispatch dd{};
    {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        CmdBindState& st = g_cmd_state[commandBuffer];
        if (st.device == VK_NULL_HANDLE && !g_device_dispatch.empty()) {
            st.device = g_device_dispatch.begin()->first;
        }
        st.bound_ib = buffer;
        auto dit = g_device_dispatch.find(st.device);
        if (dit != g_device_dispatch.end()) dd = dit->second;
        else if (!g_device_dispatch.empty()) dd = g_device_dispatch.begin()->second;
    }
    if (dd.bind_index_buffer) {
        dd.bind_index_buffer(commandBuffer, buffer, offset, indexType);
    }
}

static VKAPI_ATTR void VKAPI_CALL xxmi_vkCmdBindDescriptorSets(
    VkCommandBuffer commandBuffer,
    VkPipelineBindPoint pipelineBindPoint,
    VkPipelineLayout layout,
    uint32_t firstSet,
    uint32_t descriptorSetCount,
    const VkDescriptorSet* pDescriptorSets,
    uint32_t dynamicOffsetCount,
    const uint32_t* pDynamicOffsets)
{
    DeviceDispatch dd{};
    {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        CmdBindState& st = g_cmd_state[commandBuffer];
        if (st.device == VK_NULL_HANDLE && !g_device_dispatch.empty()) {
            st.device = g_device_dispatch.begin()->first;
        }
        if (pDescriptorSets) {
            for (uint32_t i = 0; i < descriptorSetCount; ++i) {
                const uint32_t slot = firstSet + i;
                if (slot < 4u) st.bound_ds[slot] = pDescriptorSets[i];
            }
        }
        auto dit = g_device_dispatch.find(st.device);
        if (dit != g_device_dispatch.end()) dd = dit->second;
        else if (!g_device_dispatch.empty()) dd = g_device_dispatch.begin()->second;
    }
    if (dd.bind_descriptor_sets) {
        dd.bind_descriptor_sets(
            commandBuffer, pipelineBindPoint, layout, firstSet,
            descriptorSetCount, pDescriptorSets, dynamicOffsetCount, pDynamicOffsets);
    }
}

static std::atomic<uint64_t> g_draw_calls{0};
static std::atomic<uint64_t> g_dispatch_calls{0};

static VKAPI_ATTR void VKAPI_CALL xxmi_vkCmdDispatch(
    VkCommandBuffer cmd, uint32_t groupCountX, uint32_t groupCountY, uint32_t groupCountZ)
{
    const uint64_t n = g_dispatch_calls.fetch_add(1, std::memory_order_relaxed) + 1;
    if (n == 1 || n == 100 || n == 1000) {
        XXMI_LOGI("vkCmdDispatch milestone #%llu (groups=%ux%ux%u)",
                  static_cast<unsigned long long>(n), groupCountX, groupCountY, groupCountZ);
    }
    if (XxmiRuntime* rt = g_runtime_ptr.load(std::memory_order_acquire)) {
        rt->record_dispatch();
    }
    CmdBindState st{};
    const DeviceDispatch dd = get_cmd_dispatch_copy(cmd, st);
    if (dd.cmd_dispatch) {
        dd.cmd_dispatch(cmd, groupCountX, groupCountY, groupCountZ);
    }
}

static VKAPI_ATTR void VKAPI_CALL xxmi_vkCmdDrawIndexed(
    VkCommandBuffer cmd, uint32_t indexCount, uint32_t instanceCount,
    uint32_t firstIndex, int32_t vertexOffset, uint32_t firstInstance)
{
    const uint64_t n = g_draw_calls.fetch_add(1, std::memory_order_relaxed) + 1;
    if (n == 1 || n == 100 || n == 1000) {
        XXMI_LOGI("vkCmdDrawIndexed milestone #%llu (indexCount=%u firstIndex=%u)",
                  static_cast<unsigned long long>(n), indexCount, firstIndex);
    }
    DeviceDispatch dd{};
    uint64_t target_hash = 0;
    {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        CmdBindState st{};
        auto cit = g_cmd_state.find(cmd);
        if (cit != g_cmd_state.end()) {
            st = cit->second;
            auto dit = g_device_dispatch.find(st.device);
            if (dit != g_device_dispatch.end()) dd = dit->second;
        }
        if (dd.cmd_draw_indexed == nullptr && !g_device_dispatch.empty()) {
            dd = g_device_dispatch.begin()->second;
        }
        if (st.bound_ib != VK_NULL_HANDLE) {
            auto it = g_buffer_hashes.find(st.bound_ib);
            if (it != g_buffer_hashes.end()) target_hash = it->second;
        }
        if (target_hash == 0 && st.bound_vbs[0] != VK_NULL_HANDLE) {
            auto it = g_buffer_hashes.find(st.bound_vbs[0]);
            if (it != g_buffer_hashes.end()) target_hash = it->second;
        }
    }

    if (XxmiRuntime* rt = g_runtime_ptr.load(std::memory_order_acquire)) {
        const DrawEvalResult eval = rt->evaluate_draw(target_hash, indexCount, firstIndex);
        if (eval.skip_draw) {
            return;
        }
    }

    if (dd.cmd_draw_indexed) {
        dd.cmd_draw_indexed(cmd, indexCount, instanceCount, firstIndex, vertexOffset, firstInstance);
    }
}

static VKAPI_ATTR PFN_vkVoidFunction VKAPI_CALL xxmi_vkGetDeviceProcAddr(
    VkDevice device, const char* pName)
{
#ifdef __ANDROID__
    SHADOWHOOK_STACK_SCOPE();
#endif
    g_gdpa_hits.fetch_add(1, std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        if (g_device_dispatch.find(device) == g_device_dispatch.end()) {
            g_device_dispatch[device] = DeviceDispatch{};
            XXMI_LOGI("First vkGetDeviceProcAddr for VkDevice=%p (sym=%s)",
                      static_cast<void*>(device), pName ? pName : "<null>");
        }
    }
    PFN_vkVoidFunction real_fn = g_orig_gdpa(device, pName);
    if (!real_fn || !pName) return real_fn;

    XxmiRuntime* rt = g_runtime_ptr.load(std::memory_order_acquire);
    if (rt == nullptr || !rt->has_rules()) {
        return real_fn;
    }

    if (std::strcmp(pName, "vkCreateBuffer") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].create_buffer = reinterpret_cast<PFN_vkCreateBuffer>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkCreateBuffer);
    }
    if (std::strcmp(pName, "vkDestroyBuffer") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].destroy_buffer = reinterpret_cast<PFN_vkDestroyBuffer>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkDestroyBuffer);
    }
    if (std::strcmp(pName, "vkCreateImage") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].create_image = reinterpret_cast<PFN_vkCreateImage>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkCreateImage);
    }
    if (std::strcmp(pName, "vkDestroyImage") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].destroy_image = reinterpret_cast<PFN_vkDestroyImage>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkDestroyImage);
    }
    if (std::strcmp(pName, "vkFreeCommandBuffers") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].free_command_buffers =
            reinterpret_cast<PFN_vkFreeCommandBuffers>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkFreeCommandBuffers);
    }
    if (std::strcmp(pName, "vkResetCommandBuffer") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].reset_command_buffer =
            reinterpret_cast<PFN_vkResetCommandBuffer>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkResetCommandBuffer);
    }
    if (std::strcmp(pName, "vkCmdBindVertexBuffers") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].bind_vertex_buffers =
            reinterpret_cast<PFN_vkCmdBindVertexBuffers>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkCmdBindVertexBuffers);
    }
    if (std::strcmp(pName, "vkCmdBindIndexBuffer") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].bind_index_buffer =
            reinterpret_cast<PFN_vkCmdBindIndexBuffer>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkCmdBindIndexBuffer);
    }
    if (std::strcmp(pName, "vkCmdBindDescriptorSets") == 0) {
        std::lock_guard<std::mutex> lock(g_dispatch_mu);
        g_device_dispatch[device].bind_descriptor_sets =
            reinterpret_cast<PFN_vkCmdBindDescriptorSets>(real_fn);
        return reinterpret_cast<PFN_vkVoidFunction>(&xxmi_vkCmdBindDescriptorSets);
    }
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
        if (g_orig_gdpa == nullptr) {
            g_orig_gdpa = reinterpret_cast<PFN_vkGetDeviceProcAddr>(real_fn);
        }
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
