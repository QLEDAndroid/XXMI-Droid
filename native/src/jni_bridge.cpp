#include "../include/vk_hook_bootstrap.hpp"
#include "../include/xxmi_converter.hpp"
#include "../include/xxmi_ipc.hpp"
#include "../include/xxmivk_runtime.hpp"

#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <sstream>
#include <string>
#include <vector>
#include <vulkan/vulkan.h>

namespace {

XxmiRuntime g_runtime;
IpcServer g_ipc_server;

std::string json_escape(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 4);
    for (char c : s) {
        if (c == '"' || c == '\\') {
            out.push_back('\\');
            out.push_back(c);
        } else if (static_cast<unsigned char>(c) >= 0x20) {
            out.push_back(c);
        }
    }
    return out;
}

} // namespace

extern "C" __attribute__((visibility("default"))) void xxmi_zygisk_init(const char* manifest_path_cstr)
{
    const std::string manifest_path = (manifest_path_cstr != nullptr) ? manifest_path_cstr : "";
    set_vulkan_runtime(&g_runtime);
    const bool hooks_ok = init_vulkan_preinit_hooks();

    std::vector<std::string> warnings;
    if (!manifest_path.empty()) {
        g_runtime.load_manifest(manifest_path, warnings);
    }
    const bool ipc_ok = g_ipc_server.start(&g_runtime, manifest_path, hooks_ok);
    const RuntimeStats st = g_runtime.get_stats();
    __android_log_print(
        ANDROID_LOG_INFO,
        "XXMI_VK",
        "xxmi_zygisk_init(manifest=%s): hooks_ok=%d ipc_ok=%d bundles=%u assets=%u rules=%u vars=%u",
        manifest_path.c_str(),
        hooks_ok ? 1 : 0,
        ipc_ok ? 1 : 0,
        st.loaded_bundles,
        st.total_assets,
        st.total_rules,
        st.total_vars);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xxmidroid_launcher_XxmiNativeBridge_nativeInitRuntime(
    JNIEnv* env, jobject /*thiz*/, jstring manifest_path_jstr, jboolean start_ipc)
{
    std::string manifest_path;
    if (manifest_path_jstr != nullptr) {
        const char* raw = env->GetStringUTFChars(manifest_path_jstr, nullptr);
        if (raw != nullptr) {
            manifest_path = raw;
            env->ReleaseStringUTFChars(manifest_path_jstr, raw);
        }
    }

    set_vulkan_runtime(&g_runtime);
    const bool hooks_ok = init_vulkan_preinit_hooks();

    std::vector<std::string> warnings;
    if (!manifest_path.empty()) {
        g_runtime.load_manifest(manifest_path, warnings);
    }

    const bool ipc_ok = (start_ipc == JNI_TRUE)
        ? g_ipc_server.start(&g_runtime, manifest_path, hooks_ok)
        : g_ipc_server.is_running();
    const RuntimeStats st = g_runtime.get_stats();

    std::ostringstream oss;
    oss << "{\"hooks_ok\":" << (hooks_ok ? "true" : "false")
        << ",\"ipc_running\":" << (ipc_ok ? "true" : "false")
        << ",\"loaded_bundles\":" << st.loaded_bundles
        << ",\"total_assets\":" << st.total_assets
        << ",\"total_rules\":" << st.total_rules
        << ",\"total_vars\":" << st.total_vars
        << ",\"sh_init_errno\":" << get_sh_init_errno()
        << ",\"sh_gipa_errno\":" << get_sh_gipa_errno()
        << ",\"sh_gdpa_errno\":" << get_sh_gdpa_errno()
        << ",\"sh_err_msg\":\"" << json_escape(get_sh_err_msg()) << "\""
        << ",\"warnings\":[";
    for (size_t i = 0; i < warnings.size(); ++i) {
        if (i > 0) oss << ",";
        oss << "\"" << json_escape(warnings[i]) << "\"";
    }
    oss << "]}";
    return env->NewStringUTF(oss.str().c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xxmidroid_launcher_XxmiNativeBridge_nativeConvertModDir(
    JNIEnv* env, jobject /*thiz*/,
    jstring input_dir_jstr, jstring output_bundle_jstr, jstring target_game_jstr,
    jboolean low_ram_astc, jint max_tex_dim)
{
    auto read_jstr = [&](jstring js) -> std::string {
        if (js == nullptr) return "";
        const char* raw = env->GetStringUTFChars(js, nullptr);
        if (raw == nullptr) return "";
        std::string out(raw);
        env->ReleaseStringUTFChars(js, raw);
        return out;
    };

    const std::string input_dir = read_jstr(input_dir_jstr);
    const std::string output_bundle = read_jstr(output_bundle_jstr);
    const std::string target_game = read_jstr(target_game_jstr);
    const bool low_ram = (low_ram_astc == JNI_TRUE);
    const uint32_t max_dim = (max_tex_dim > 0) ? static_cast<uint32_t>(max_tex_dim) : 0u;

    const ConvertResult cr = convert_mod_dir_to_xxmivk(
        input_dir, output_bundle, target_game, low_ram, max_dim);

    std::ostringstream oss;
    oss << "{\"ok\":" << (cr.ok ? "true" : "false")
        << ",\"assets\":" << cr.assets
        << ",\"rules\":" << cr.rules
        << ",\"vars\":" << cr.vars
        << ",\"textures_decoded\":" << cr.textures_decoded
        << ",\"error_message\":\"" << json_escape(cr.error_message) << "\""
        << ",\"warnings\":[";
    for (size_t i = 0; i < cr.warnings.size(); ++i) {
        if (i > 0) oss << ",";
        oss << "\"" << json_escape(cr.warnings[i]) << "\"";
    }
    oss << "]}";
    return env->NewStringUTF(oss.str().c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_xxmidroid_launcher_XxmiNativeBridge_nativeRunVulkanProbe(
    JNIEnv* env, jobject /*thiz*/)
{
    std::string gpu_name = "unavailable";
    std::string api_version_str = "0.0.0";
    bool astc_ldr = false;
    bool astc_hdr = false;

    void* vk_lib = ::dlopen("libvulkan.so", RTLD_NOW | RTLD_GLOBAL);
    if (vk_lib != nullptr) {
        auto gipa = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
            ::dlsym(vk_lib, "vkGetInstanceProcAddr"));
        if (gipa != nullptr) {
            auto create_instance = reinterpret_cast<PFN_vkCreateInstance>(
                gipa(VK_NULL_HANDLE, "vkCreateInstance"));
            if (create_instance != nullptr) {
                VkApplicationInfo app_info{};
                app_info.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
                app_info.pApplicationName = "XXMI-Droid-Probe";
                app_info.applicationVersion = VK_MAKE_VERSION(0, 1, 0);
                app_info.pEngineName = "XXMI";
                app_info.engineVersion = VK_MAKE_VERSION(0, 1, 0);
                app_info.apiVersion = VK_API_VERSION_1_0;

                VkInstanceCreateInfo ci{};
                ci.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
                ci.pApplicationInfo = &app_info;

                VkInstance instance = VK_NULL_HANDLE;
                if (create_instance(&ci, nullptr, &instance) == VK_SUCCESS && instance != VK_NULL_HANDLE) {
                    auto enum_phys = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(
                        gipa(instance, "vkEnumeratePhysicalDevices"));
                    auto get_props = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(
                        gipa(instance, "vkGetPhysicalDeviceProperties"));
                    auto get_feats = reinterpret_cast<PFN_vkGetPhysicalDeviceFeatures>(
                        gipa(instance, "vkGetPhysicalDeviceFeatures"));
                    auto enum_dev_ext = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(
                        gipa(instance, "vkEnumerateDeviceExtensionProperties"));
                    auto get_qfam = reinterpret_cast<PFN_vkGetPhysicalDeviceQueueFamilyProperties>(
                        gipa(instance, "vkGetPhysicalDeviceQueueFamilyProperties"));
                    auto create_dev = reinterpret_cast<PFN_vkCreateDevice>(
                        gipa(instance, "vkCreateDevice"));
                    auto destroy_dev = reinterpret_cast<PFN_vkDestroyDevice>(
                        gipa(instance, "vkDestroyDevice"));
                    auto gdpa = reinterpret_cast<PFN_vkGetDeviceProcAddr>(
                        gipa(instance, "vkGetDeviceProcAddr"));
                    auto destroy_inst = reinterpret_cast<PFN_vkDestroyInstance>(
                        gipa(instance, "vkDestroyInstance"));

                    uint32_t dev_count = 0;
                    if (enum_phys && enum_phys(instance, &dev_count, nullptr) == VK_SUCCESS && dev_count > 0) {
                        std::vector<VkPhysicalDevice> phys_devs(dev_count);
                        if (enum_phys(instance, &dev_count, phys_devs.data()) == VK_SUCCESS) {
                            VkPhysicalDevice pd = phys_devs[0];
                            if (get_props) {
                                VkPhysicalDeviceProperties props{};
                                get_props(pd, &props);
                                gpu_name = props.deviceName;
                                std::ostringstream ver;
                                ver << VK_VERSION_MAJOR(props.apiVersion) << "."
                                    << VK_VERSION_MINOR(props.apiVersion) << "."
                                    << VK_VERSION_PATCH(props.apiVersion);
                                api_version_str = ver.str();
                            }
                            if (get_feats) {
                                VkPhysicalDeviceFeatures feats{};
                                get_feats(pd, &feats);
                                astc_ldr = (feats.textureCompressionASTC_LDR == VK_TRUE);
                            }
                            if (enum_dev_ext) {
                                uint32_t ext_count = 0;
                                if (enum_dev_ext(pd, nullptr, &ext_count, nullptr) == VK_SUCCESS && ext_count > 0) {
                                    std::vector<VkExtensionProperties> exts(ext_count);
                                    if (enum_dev_ext(pd, nullptr, &ext_count, exts.data()) == VK_SUCCESS) {
                                        for (const auto& ext : exts) {
                                            if (std::strcmp(ext.extensionName, "VK_EXT_texture_compression_astc_hdr") == 0) {
                                                astc_hdr = true;
                                                break;
                                            }
                                        }
                                    }
                                }
                            }
                            if (get_qfam && create_dev && gdpa && destroy_dev) {
                                uint32_t q_count = 0;
                                get_qfam(pd, &q_count, nullptr);
                                if (q_count > 0) {
                                    float prio = 1.0f;
                                    VkDeviceQueueCreateInfo qci{};
                                    qci.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
                                    qci.queueFamilyIndex = 0;
                                    qci.queueCount = 1;
                                    qci.pQueuePriorities = &prio;

                                    VkDeviceCreateInfo dci{};
                                    dci.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
                                    dci.queueCreateInfoCount = 1;
                                    dci.pQueueCreateInfos = &qci;

                                    VkDevice dev = VK_NULL_HANDLE;
                                    if (create_dev(pd, &dci, nullptr, &dev) == VK_SUCCESS && dev != VK_NULL_HANDLE) {
                                        (void)gdpa(dev, "vkCreateBuffer");
                                        (void)gdpa(dev, "vkDestroyBuffer");
                                        (void)gdpa(dev, "vkCreateImage");
                                        (void)gdpa(dev, "vkDestroyImage");
                                        (void)gdpa(dev, "vkCmdBindVertexBuffers");
                                        (void)gdpa(dev, "vkCmdBindIndexBuffer");
                                        (void)gdpa(dev, "vkCmdBindDescriptorSets");
                                        (void)gdpa(dev, "vkCmdDrawIndexed");
                                        (void)gdpa(dev, "vkCmdDispatch");
                                        destroy_dev(dev, nullptr);
                                    }
                                }
                            }
                        }
                    }
                    if (destroy_inst) {
                        destroy_inst(instance, nullptr);
                    }
                }
            }
        }
    }

    std::ostringstream oss;
    oss << "{\"gpu_name\":\"" << json_escape(gpu_name) << "\""
        << ",\"deviceName\":\"" << json_escape(gpu_name) << "\""
        << ",\"apiVersion\":\"" << api_version_str << "\""
        << ",\"textureCompressionASTC_LDR\":" << (astc_ldr ? "true" : "false")
        << ",\"astc_hdr\":" << (astc_hdr ? "true" : "false")
        << ",\"gipa_hits\":" << get_gipa_hits()
        << ",\"gdpa_hits\":" << get_gdpa_hits()
        << ",\"hooks_ok\":" << (are_vulkan_hooks_active() ? "true" : "false")
        << ",\"sh_init_errno\":" << get_sh_init_errno()
        << ",\"sh_gipa_errno\":" << get_sh_gipa_errno()
        << ",\"sh_gdpa_errno\":" << get_sh_gdpa_errno()
        << ",\"sh_err_msg\":\"" << json_escape(get_sh_err_msg()) << "\""
        << "}";
    return env->NewStringUTF(oss.str().c_str());
}
