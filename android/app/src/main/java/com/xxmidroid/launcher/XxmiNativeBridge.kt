package com.xxmidroid.launcher

object XxmiNativeBridge {
    init {
        System.loadLibrary("xxmi_vk")
    }

    external fun nativeInitRuntime(manifestPath: String): String
    external fun nativeRunVulkanProbe(): String
    external fun nativeConvertModDir(
        inputDir: String,
        outputBundlePath: String,
        targetGame: String,
    ): String
}
