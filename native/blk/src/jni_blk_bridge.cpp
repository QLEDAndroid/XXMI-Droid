#include "xxmi_blk.hpp"

#include <jni.h>
#include <cstring>
#include <vector>

namespace {

bool fillKeysFromJni(
    JNIEnv* env,
    jbyteArray jShiftRow,
    jbyteArray jKey,
    jbyteArray jMul,
    jbyteArray jSbox,
    jbyteArray jStreamKey,
    xxmi::blk::Mhy1Keys& out) {
    if (!jShiftRow || !jKey || !jMul || !jSbox || !jStreamKey) return false;
    if (env->GetArrayLength(jShiftRow) < 16 ||
        env->GetArrayLength(jKey) < 16 ||
        env->GetArrayLength(jMul) < 16 ||
        env->GetArrayLength(jSbox) < 256 ||
        env->GetArrayLength(jStreamKey) < 16) {
        return false;
    }
    env->GetByteArrayRegion(jShiftRow, 0, 16, reinterpret_cast<jbyte*>(out.shift_row));
    env->GetByteArrayRegion(jKey, 0, 16, reinterpret_cast<jbyte*>(out.key));
    env->GetByteArrayRegion(jMul, 0, 16, reinterpret_cast<jbyte*>(out.mul));
    env->GetByteArrayRegion(jSbox, 0, 256, reinterpret_cast<jbyte*>(out.sbox));
    env->GetByteArrayRegion(jStreamKey, 0, 16, reinterpret_cast<jbyte*>(out.stream_key));
    return true;
}

jbyteArray toJByteArray(JNIEnv* env, const std::vector<uint8_t>& vec) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(vec.size()));
    if (!arr) return nullptr;
    if (!vec.empty()) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(vec.size()), reinterpret_cast<const jbyte*>(vec.data()));
    }
    return arr;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_xxmidroid_launcher_XxmiBlkBridge_nativeXxh64(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jBytes,
    jlong jSeed) {
    if (!jBytes) return 0;
    const jsize len = env->GetArrayLength(jBytes);
    jbyte* ptr = env->GetByteArrayElements(jBytes, nullptr);
    if (!ptr) return 0;
    const uint64_t h = xxmi::blk::xxh64(
        reinterpret_cast<const uint8_t*>(ptr),
        static_cast<size_t>(len),
        static_cast<uint64_t>(jSeed));
    env->ReleaseByteArrayElements(jBytes, ptr, JNI_ABORT);
    return static_cast<jlong>(h);
}

JNIEXPORT jbyteArray JNICALL
Java_com_xxmidroid_launcher_XxmiBlkBridge_nativeMhy1DecryptFrame(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jFrame,
    jbyteArray jShiftRow,
    jbyteArray jKey,
    jbyteArray jMul,
    jbyteArray jSbox,
    jbyteArray jStreamKey) {
    if (!jFrame) return nullptr;
    xxmi::blk::Mhy1Keys keys;
    if (!fillKeysFromJni(env, jShiftRow, jKey, jMul, jSbox, jStreamKey, keys)) {
        return nullptr;
    }
    const jsize len = env->GetArrayLength(jFrame);
    jbyte* ptr = env->GetByteArrayElements(jFrame, nullptr);
    if (!ptr) return nullptr;
    std::vector<uint8_t> plain;
    const bool ok = xxmi::blk::mhy1DecryptFrame(
        reinterpret_cast<const uint8_t*>(ptr),
        static_cast<size_t>(len),
        keys,
        plain);
    env->ReleaseByteArrayElements(jFrame, ptr, JNI_ABORT);
    return ok ? toJByteArray(env, plain) : nullptr;
}

JNIEXPORT jbyteArray JNICALL
Java_com_xxmidroid_launcher_XxmiBlkBridge_nativeMhy1EncryptFrame(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jPlain,
    jint jSeed,
    jbyteArray jShiftRow,
    jbyteArray jKey,
    jbyteArray jMul,
    jbyteArray jSbox,
    jbyteArray jStreamKey) {
    if (!jPlain) return nullptr;
    xxmi::blk::Mhy1Keys keys;
    if (!fillKeysFromJni(env, jShiftRow, jKey, jMul, jSbox, jStreamKey, keys)) {
        return nullptr;
    }
    const jsize len = env->GetArrayLength(jPlain);
    jbyte* ptr = env->GetByteArrayElements(jPlain, nullptr);
    if (!ptr) return nullptr;
    std::vector<uint8_t> frame;
    const bool ok = xxmi::blk::mhy1EncryptFrame(
        reinterpret_cast<const uint8_t*>(ptr),
        static_cast<size_t>(len),
        keys,
        static_cast<uint32_t>(jSeed),
        frame);
    env->ReleaseByteArrayElements(jPlain, ptr, JNI_ABORT);
    return ok ? toJByteArray(env, frame) : nullptr;
}

JNIEXPORT jbyteArray JNICALL
Java_com_xxmidroid_launcher_XxmiBlkBridge_nativeOodleDecode(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jCompressed,
    jint jUncompressedSize) {
    if (!jCompressed || jUncompressedSize < 0) return nullptr;
    const jsize len = env->GetArrayLength(jCompressed);
    jbyte* ptr = env->GetByteArrayElements(jCompressed, nullptr);
    if (!ptr) return nullptr;
    std::vector<uint8_t> plain;
    const bool ok = xxmi::blk::oodleDecode(
        reinterpret_cast<const uint8_t*>(ptr),
        static_cast<size_t>(len),
        static_cast<size_t>(jUncompressedSize),
        plain);
    env->ReleaseByteArrayElements(jCompressed, ptr, JNI_ABORT);
    return ok ? toJByteArray(env, plain) : nullptr;
}

JNIEXPORT jbyteArray JNICALL
Java_com_xxmidroid_launcher_XxmiBlkBridge_nativeOodleWriteLiteralFrames(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jRaw) {
    if (!jRaw) return nullptr;
    const jsize len = env->GetArrayLength(jRaw);
    jbyte* ptr = env->GetByteArrayElements(jRaw, nullptr);
    if (!ptr) return nullptr;
    std::vector<uint8_t> compressed;
    const bool ok = xxmi::blk::oodleWriteLiteralFrames(
        reinterpret_cast<const uint8_t*>(ptr),
        static_cast<size_t>(len),
        compressed);
    env->ReleaseByteArrayElements(jRaw, ptr, JNI_ABORT);
    return ok ? toJByteArray(env, compressed) : nullptr;
}

JNIEXPORT jstring JNICALL
Java_com_xxmidroid_launcher_XxmiBlkBridge_nativeProbeBundleIndex(
    JNIEnv* env,
    jobject /*thiz*/,
    jbyteArray jDecodedData) {
    if (!jDecodedData) return env->NewStringUTF(R"({"found":false,"reason":"null_input"})");
    const jsize len = env->GetArrayLength(jDecodedData);
    jbyte* ptr = env->GetByteArrayElements(jDecodedData, nullptr);
    if (!ptr) return env->NewStringUTF(R"({"found":false,"reason":"oom"})");
    const std::string json = xxmi::blk::probeBundleIndexJson(
        reinterpret_cast<const uint8_t*>(ptr),
        static_cast<size_t>(len));
    env->ReleaseByteArrayElements(jDecodedData, ptr, JNI_ABORT);
    return env->NewStringUTF(json.c_str());
}

} // extern "C"
