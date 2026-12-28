#pragma once

#include <cstdint>

extern "C" {
bool init_vulkan_preinit_hooks();
bool are_vulkan_hooks_active();
uint64_t get_gipa_hits();
uint64_t get_gdpa_hits();
}
