#include "zygisk.hpp"

#include <android/log.h>
#include <dlfcn.h>
#include <fstream>
#include <sstream>
#include <string>
#include <unistd.h>

namespace {

constexpr const char* TAG = "XXMI_ZYGISK";
constexpr const char* LIB_XXMI_VK_PATH = "/data/local/tmp/xxmi/lib/arm64-v8a/libxxmi_vk.so";

bool manifest_has_enabled_true(const std::string& path) {
    if (::access(path.c_str(), R_OK) != 0) {
        return false;
    }
    std::ifstream ifs(path);
    if (!ifs.is_open()) {
        return false;
    }
    std::ostringstream ss;
    ss << ifs.rdbuf();
    const std::string text = ss.str();
    const size_t key_pos = text.find("\"enabled\"");
    if (key_pos == std::string::npos) {
        return false;
    }
    size_t pos = text.find(':', key_pos + 9);
    if (pos == std::string::npos) {
        return false;
    }
    ++pos;
    while (pos < text.size() &&
           (text[pos] == ' ' || text[pos] == '\t' || text[pos] == '\n' || text[pos] == '\r')) {
        ++pos;
    }
    return text.compare(pos, 4, "true") == 0;
}

std::string jstring_to_std(JNIEnv* env, jstring s) {
    if (env == nullptr || s == nullptr) return "";
    const char* raw = env->GetStringUTFChars(s, nullptr);
    if (raw == nullptr) return "";
    std::string out(raw);
    env->ReleaseStringUTFChars(s, raw);
    return out;
}

std::string extract_package_name(JNIEnv* env, const zygisk::AppSpecializeArgs* args) {
    if (args->package_name != nullptr && *args->package_name != nullptr) {
        std::string pkg = jstring_to_std(env, *args->package_name);
        if (!pkg.empty()) return pkg;
    }
    std::string nice = jstring_to_std(env, args->nice_name);
    const size_t colon = nice.find(':');
    if (colon != std::string::npos) {
        nice.resize(colon);
    }
    if (!nice.empty()) return nice;

    std::string data_dir = jstring_to_std(env, args->app_data_dir);
    const size_t slash = data_dir.find_last_of('/');
    if (slash != std::string::npos && slash + 1 < data_dir.size()) {
        return data_dir.substr(slash + 1);
    }
    return "";
}

} // namespace

class XxmiZygiskModule : public zygisk::ModuleBase {
public:
    void onLoad(zygisk::Api* api, JNIEnv* env) override {
        api_ = api;
        env_ = env;
    }

    void preAppSpecialize(zygisk::AppSpecializeArgs* args) override {
        pkg_ = extract_package_name(env_, args);
        if (pkg_.empty()) {
            api_->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        manifest_path_ = "/data/local/tmp/xxmi/games/" + pkg_ + "/active_manifest.json";
        if (!manifest_has_enabled_true(manifest_path_)) {
            should_inject_ = false;
            api_->setOption(zygisk::DLCLOSE_MODULE_LIBRARY);
            return;
        }
        should_inject_ = true;
    }

    void postAppSpecialize([[maybe_unused]] const zygisk::AppSpecializeArgs* args) override {
        if (!should_inject_) {
            return;
        }
        void* handle = ::dlopen(LIB_XXMI_VK_PATH, RTLD_NOW | RTLD_GLOBAL);
        if (handle == nullptr) {
            __android_log_print(
                ANDROID_LOG_ERROR,
                TAG,
                "dlopen(%s) failed for %s: %s",
                LIB_XXMI_VK_PATH,
                pkg_.c_str(),
                ::dlerror());
            return;
        }
        using InitFn = void (*)(const char*);
        auto init_fn = reinterpret_cast<InitFn>(::dlsym(handle, "xxmi_zygisk_init"));
        if (init_fn == nullptr) {
            __android_log_print(
                ANDROID_LOG_ERROR,
                TAG,
                "dlsym(xxmi_zygisk_init) failed for %s: %s",
                pkg_.c_str(),
                ::dlerror());
            return;
        }
        __android_log_print(
            ANDROID_LOG_INFO,
            TAG,
            "Injecting pre-Vulkan runtime into %s (%s)",
            pkg_.c_str(),
            manifest_path_.c_str());
        init_fn(manifest_path_.c_str());
    }

private:
    zygisk::Api* api_ = nullptr;
    JNIEnv* env_ = nullptr;
    std::string pkg_;
    std::string manifest_path_;
    bool should_inject_ = false;
};

REGISTER_ZYGISK_MODULE(XxmiZygiskModule)
