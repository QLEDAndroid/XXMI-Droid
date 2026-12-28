package com.xxmidroid.launcher

object XxmiNativeBridge {
    init {
        System.loadLibrary("xxmi_vk")
    }

    external fun nativeInitRuntime(manifestPath: String, startIpc: Boolean = true): String
    external fun nativeRunVulkanProbe(): String
    external fun nativeConvertModDir(
        inputDir: String,
        outputBundlePath: String,
        targetGame: String,
        lowRamAstc: Boolean = false,
        maxTexDim: Int = 0,
    ): String
}
