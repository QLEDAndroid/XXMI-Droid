// Standard Zygisk API v4 header (compatible with Magisk / ZygiskNext / ReZygisk)
#pragma once

#include <cstdint>
#include <jni.h>
#include <sys/types.h>

#define ZYGISK_API_VERSION 4

namespace zygisk {

struct Api;
class ModuleBase;

struct AppSpecializeArgs {
    jint& uid;
    jint& gid;
    jintArray& gids;
    jint& runtime_flags;
    jobjectArray& rlimits;
    jint& mount_external;
    jstring& se_info;
    jstring& nice_name;
    jstring& instruction_set;
    jstring& app_data_dir;

    jintArray* fds_to_ignore;
    jboolean* is_child_zygote;
    jstring* package_name;
    jobjectArray* pkg_data_info_list;
    jobjectArray* whitelisted_data_info_list;
    jboolean* mount_data_mirror;
    jboolean* mount_storage_mirror;

    AppSpecializeArgs() = delete;
};

struct ServerSpecializeArgs {
    jint& uid;
    jint& gid;
    jintArray& gids;
    jint& runtime_flags;
    jlong& permitted_capabilities;
    jlong& effective_capabilities;

    ServerSpecializeArgs() = delete;
};

enum Option : int {
    DLCLOSE_MODULE_LIBRARY = 0,
    FORCE_DENYLIST_UNMOUNT = 1,
};

enum StateFlag : uint32_t {
    PROCESS_GRANTED_ROOT = (1u << 0),
    PROCESS_ON_DENYLIST = (1u << 1),
};

class ModuleBase {
public:
    virtual void onLoad([[maybe_unused]] Api* api, [[maybe_unused]] JNIEnv* env) {}
    virtual void preAppSpecialize([[maybe_unused]] AppSpecializeArgs* args) {}
    virtual void postAppSpecialize([[maybe_unused]] const AppSpecializeArgs* args) {}
    virtual void preServerSpecialize([[maybe_unused]] ServerSpecializeArgs* args) {}
    virtual void postServerSpecialize([[maybe_unused]] const ServerSpecializeArgs* args) {}
    virtual ~ModuleBase() = default;
};

namespace internal {
struct api_table {
    void* impl;
    bool (*registerModule)(api_table*, ModuleBase*);
    void (*hookJniNativeMethods)(JNIEnv*, const char*, JNINativeMethod*, int);
    union {
        void (*pltHookRegister)(const char*, const char*, void*, void**);
        void (*pltHookRegisterV4)(dev_t, ino_t, const char*, void*, void**);
    };
    void (*pltHookExclude)(const char*, const char*);
    bool (*pltHookCommit)();
    int (*connectCompanion)(void*);
    void (*setOption)(void*, Option);
    int (*getModuleDir)(void*);
    uint32_t (*getFlags)(void*);
    bool (*exemptFd)(int);
};
} // namespace internal

struct Api {
    void hookJniNativeMethods(JNIEnv* env, const char* className, JNINativeMethod* methods, int numMethods) {
        tbl->hookJniNativeMethods(env, className, methods, numMethods);
    }

    void pltHookRegister(dev_t dev, ino_t inode, const char* symbol, void* newFunc, void** oldFunc) {
        tbl->pltHookRegisterV4(dev, inode, symbol, newFunc, oldFunc);
    }

    bool pltHookCommit() {
        return tbl->pltHookCommit();
    }

    int connectCompanion() {
        return tbl->connectCompanion(tbl->impl);
    }

    void setOption(Option opt) {
        tbl->setOption(tbl->impl, opt);
    }

    int getModuleDir() {
        return tbl->getModuleDir(tbl->impl);
    }

    uint32_t getFlags() {
        return tbl->getFlags(tbl->impl);
    }

    bool exemptFd(int fd) {
        return tbl->exemptFd(fd);
    }

private:
    internal::api_table* tbl;
    template <class T>
    friend void entry_impl(internal::api_table*, JNIEnv*);
};

namespace internal {
template <class T>
struct module_abi {
    long api_version = ZYGISK_API_VERSION;
    T* impl = nullptr;
    void (*preAppSpecialize)(T*, AppSpecializeArgs*) = [](T* m, AppSpecializeArgs* a) {
        m->preAppSpecialize(a);
    };
    void (*postAppSpecialize)(T*, const AppSpecializeArgs*) = [](T* m, const AppSpecializeArgs* a) {
        m->postAppSpecialize(a);
    };
    void (*preServerSpecialize)(T*, ServerSpecializeArgs*) = [](T* m, ServerSpecializeArgs* a) {
        m->preServerSpecialize(a);
    };
    void (*postServerSpecialize)(T*, const ServerSpecializeArgs*) = [](T* m, const ServerSpecializeArgs* a) {
        m->postServerSpecialize(a);
    };
};
} // namespace internal

template <class T>
void entry_impl(internal::api_table* table, JNIEnv* env) {
    static T module;
    static Api api;
    static internal::module_abi<T> abi;
    api.tbl = table;
    abi.impl = &module;
    if (table->registerModule(table, reinterpret_cast<ModuleBase*>(&abi))) {
        module.onLoad(&api, env);
    }
}

} // namespace zygisk

#define REGISTER_ZYGISK_MODULE(clazz)                                                \
    extern "C" __attribute__((visibility("default"))) void zygisk_module_entry(      \
        zygisk::internal::api_table* table, JNIEnv* env) {                           \
        zygisk::entry_impl<clazz>(table, env);                                       \
    }
