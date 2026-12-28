#include "zygisk.hpp"

#include <android/log.h>
#include <dlfcn.h>
#include <fstream>
#include <sstream>
#include <string>
#include <unistd.h>

namespace {

constexpr const char* TAG = "XXMI_ZYGISK";

bool extract_json_bool(const std::string& text, const char* key, bool& out) {
    const std::string pattern = std::string("\"") + key + "\"";
    size_t pos = text.find(pattern);
    if (pos == std::string::npos) return false;
    pos = text.find(':', pos + pattern.size());
    if (pos == std::string::npos) return false;
    ++pos;
    while (pos < text.size() &&
           (text[pos] == ' ' || text[pos] == '\t' || text[pos] == '\n' || text[pos] == '\r')) {
        ++pos;
    }
    if (text.compare(pos, 4, "true") == 0) {
        out = true;
        return true;
    }
    if (text.compare(pos, 5, "false") == 0) {
        out = false;
        return true;
    }
    return false;
}

bool extract_json_string(const std::string& text, const char* key, std::string& out) {
    const std::string pattern = std::string("\"") + key + "\"";
    size_t pos = text.find(pattern);
    if (pos == std::string::npos) return false;
    pos = text.find(':', pos + pattern.size());
    if (pos == std::string::npos) return false;
    pos = text.find('"', pos + 1);
    if (pos == std::string::npos) return false;
    std::string val;
    for (size_t i = pos + 1; i < text.size(); ++i) {
        if (text[i] == '\\' && i + 1 < text.size()) {
            val.push_back(text[++i]);
            continue;
        }
        if (text[i] == '"') {
            out = std::move(val);
            return true;
        }
        val.push_back(text[i]);
    }
    return false;
}

bool read_trigger_json(
    const std::string& trigger_path,
    std::string& out_manifest_path,
    std::string& out_lib_path)
{
    if (::access(trigger_path.c_str(), R_OK) != 0) {
        return false;
    }
    std::ifstream ifs(trigger_path);
    if (!ifs.is_open()) {
        return false;
    }
    std::ostringstream ss;
    ss << ifs.rdbuf();
    const std::string text = ss.str();

    bool enabled = false;
    if (!extract_json_bool(text, "enabled", enabled) || !enabled) {
        return false;
    }
    if (!extract_json_string(text, "manifest_path", out_manifest_path) || out_manifest_path.empty()) {
        return false;
    }
    if (!extract_json_string(text, "lib_path", out_lib_path) || out_lib_path.empty()) {
        return false;
    }
    return true;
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
        const std::string trigger_path = "/data/local/tmp/xxmi/games/" + pkg_ + "/trigger.json";
        if (!read_trigger_json(trigger_path, manifest_path_, lib_path_)) {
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
        void* handle = ::dlopen(lib_path_.c_str(), RTLD_NOW | RTLD_GLOBAL);
        if (handle == nullptr) {
            __android_log_print(
                ANDROID_LOG_ERROR,
                TAG,
                "dlopen(%s) failed for %s: %s",
                lib_path_.c_str(),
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
            "Injecting pre-Vulkan runtime into %s (lib=%s, manifest=%s)",
            pkg_.c_str(),
            lib_path_.c_str(),
            manifest_path_.c_str());
        init_fn(manifest_path_.c_str());
    }

private:
    zygisk::Api* api_ = nullptr;
    JNIEnv* env_ = nullptr;
    std::string pkg_;
    std::string manifest_path_;
    std::string lib_path_;
    bool should_inject_ = false;
};

REGISTER_ZYGISK_MODULE(XxmiZygiskModule)
