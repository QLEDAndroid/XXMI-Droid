#pragma once

#include <cstdint>

class XxmiRuntime;

void set_vulkan_runtime(XxmiRuntime* rt);

extern "C" {
bool init_vulkan_preinit_hooks();
bool are_vulkan_hooks_active();
uint64_t get_gipa_hits();
uint64_t get_gdpa_hits();
int get_sh_init_errno();
int get_sh_gipa_errno();
int get_sh_gdpa_errno();
const char* get_sh_err_msg();
}
