#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <android/log.h>
#include <dlfcn.h>
#include <mutex>
#include <new>
#include <vector>

#define LOG_TAG "DecoderJni"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

// Rust FFI surface from core-ffi cdylib (libcore_ffi.so). Resolved with
// dlopen/dlsym so the JNI wrapper does not link against the Rust library at
// build time. Signature matches rust-core/core-ffi/src/decoder_bridge.rs.
typedef int (*cctv_decode_fn)(const uint8_t* input, size_t input_len,
                              uint8_t* out_buf, size_t out_buf_cap,
                              uint32_t* out_w, uint32_t* out_h, uint32_t* out_format);

namespace {
// Upper bound for a 1080p RGBA preview frame. The Rust bridge reports the
// required dimensions when this buffer is too small, and there is no mock
// fallback: a missing library, missing symbol, or oversized frame fails loudly.
constexpr uint32_t kMaxFrameWidth = 1920;
constexpr uint32_t kMaxFrameHeight = 1080;
constexpr size_t kMaxFrameBytes =
    static_cast<size_t>(kMaxFrameWidth) * kMaxFrameHeight * 4;
constexpr int kCctvDecodeOk = 0;
constexpr int kCctvDecodeErrBufferTooSmall = -2;
constexpr uint32_t kPixelFormatRgba8 = 2;

void* g_lib = nullptr;
cctv_decode_fn g_decode_h264 = nullptr;
std::mutex g_decode_mutex;
std::vector<uint8_t> g_out_buf;

void resolve_ffi() {
    if (g_decode_h264 != nullptr) {
        return;
    }
    if (g_lib == nullptr) {
        g_lib = dlopen("libcore_ffi.so", RTLD_NOW | RTLD_LOCAL);
        if (g_lib == nullptr) {
            LOGW("libcore_ffi.so not loadable: %s", dlerror());
            return;
        }
    }
    g_decode_h264 =
        reinterpret_cast<cctv_decode_fn>(dlsym(g_lib, "cctv_rust_decode_h264"));
    if (g_decode_h264 == nullptr) {
        LOGW("cctv_rust_decode_h264 symbol missing from libcore_ffi.so");
    }
}

void throw_runtime(JNIEnv* env, const char* message) {
    jclass ex = env->FindClass("java/lang/RuntimeException");
    if (ex != nullptr) {
        env->ThrowNew(ex, message);
    }
}
} // namespace

extern "C" JNIEXPORT jobject JNICALL
Java_id_warung_monitor_engine_DecoderJni_decodeNative(JNIEnv* env, jobject, jbyteArray jInput) {
    if (jInput == nullptr) {
        throw_runtime(env, "decodeNative: input bytes are null");
        return nullptr;
    }

    std::lock_guard<std::mutex> lock(g_decode_mutex);
    resolve_ffi();
    if (g_decode_h264 == nullptr) {
        throw_runtime(
            env,
            "decodeNative: Rust decoder unavailable (libcore_ffi.so or "
            "cctv_rust_decode_h264 missing)");
        return nullptr;
    }
    if (g_out_buf.size() < kMaxFrameBytes) {
        try {
            g_out_buf.resize(kMaxFrameBytes);
        } catch (const std::bad_alloc&) {
            throw_runtime(env, "decodeNative: unable to allocate frame buffer");
            return nullptr;
        }
    }

    jsize len = env->GetArrayLength(jInput);
    jbyte* data = env->GetByteArrayElements(jInput, nullptr);
    if (data == nullptr) {
        return nullptr; // OutOfMemoryError pending
    }

    uint32_t out_w = 0;
    uint32_t out_h = 0;
    uint32_t out_format = 0;
    int rc = g_decode_h264(reinterpret_cast<const uint8_t*>(data), static_cast<size_t>(len),
                           g_out_buf.data(), g_out_buf.size(), &out_w, &out_h, &out_format);
    env->ReleaseByteArrayElements(jInput, data, JNI_ABORT);

    if (rc != kCctvDecodeOk) {
        char msg[160];
        if (rc == kCctvDecodeErrBufferTooSmall && out_w > 0 && out_h > 0) {
            snprintf(msg, sizeof(msg),
                     "decodeNative: frame %ux%u exceeds %zu-byte buffer (code %d)",
                     out_w, out_h, g_out_buf.size(), rc);
        } else {
            snprintf(msg, sizeof(msg), "decodeNative: Rust decode failed (code %d)", rc);
        }
        throw_runtime(env, msg);
        return nullptr;
    }
    if (out_format != kPixelFormatRgba8) {
        char msg[96];
        snprintf(msg, sizeof(msg), "decodeNative: unsupported pixel format %u", out_format);
        throw_runtime(env, msg);
        return nullptr;
    }

    size_t frame_bytes = static_cast<size_t>(out_w) * out_h * 4;
    if (frame_bytes == 0 || frame_bytes > g_out_buf.size()) {
        throw_runtime(env, "decodeNative: decoder returned invalid frame dimensions");
        return nullptr;
    }

    jbyteArray pixels = env->NewByteArray(static_cast<jsize>(frame_bytes));
    if (pixels == nullptr) {
        return nullptr; // OutOfMemoryError pending
    }
    env->SetByteArrayRegion(pixels, 0, static_cast<jsize>(frame_bytes),
                            reinterpret_cast<const jbyte*>(g_out_buf.data()));

    jclass decodeResultClass = env->FindClass("id/warung/monitor/engine/DecoderJni$DecodeResult");
    if (decodeResultClass == nullptr) {
        env->DeleteLocalRef(pixels);
        return nullptr; // ClassNotFoundError pending
    }
    // DecodeResult(int width, int height, int format, byte[]) -> (III[B)V
    jmethodID constructor = env->GetMethodID(decodeResultClass, "<init>", "(III[B)V");
    if (constructor == nullptr) {
        env->DeleteLocalRef(pixels);
        env->DeleteLocalRef(decodeResultClass);
        return nullptr;
    }
    jobject result = env->NewObject(decodeResultClass, constructor,
                                    static_cast<jint>(out_w), static_cast<jint>(out_h),
                                    static_cast<jint>(out_format), pixels);
    env->DeleteLocalRef(pixels);
    env->DeleteLocalRef(decodeResultClass);
    return result;
}
