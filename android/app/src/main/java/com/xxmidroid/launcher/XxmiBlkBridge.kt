package com.xxmidroid.launcher

object XxmiBlkBridge {
    init {
        System.loadLibrary("xxmi_blk")
    }

    external fun nativeXxh64(bytes: ByteArray, seed: Long = 0L): Long

    external fun nativeMhy1DecryptFrame(
        frame: ByteArray,
        shiftRow: ByteArray,
        key: ByteArray,
        mul: ByteArray,
        sbox: ByteArray,
        streamKey: ByteArray,
    ): ByteArray?

    external fun nativeMhy1EncryptFrame(
        plain: ByteArray,
        seed: Int,
        shiftRow: ByteArray,
        key: ByteArray,
        mul: ByteArray,
        sbox: ByteArray,
        streamKey: ByteArray,
    ): ByteArray?

    external fun nativeOodleDecode(
        compressed: ByteArray,
        uncompressedSize: Int,
    ): ByteArray?

    external fun nativeOodleWriteLiteralFrames(raw: ByteArray): ByteArray?

    external fun nativeProbeBundleIndex(decodedData: ByteArray): String
}
