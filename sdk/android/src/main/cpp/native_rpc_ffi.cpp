#include <jni.h>
#include <atomic>
#include <cstdint>
#include <cstdlib>
#include <cstring>

#define NRPC_EXPORT extern "C" __attribute__((visibility("default")))

namespace {
using Callback = void (*)(int64_t, int32_t, uint8_t*, int32_t);
constexpr int32_t internalError = -32603;
std::atomic<JavaVM*> vm{nullptr};
jclass runtime;
jmethodID openMethod, closeMethod, syncMethod, asyncMethod;

// Dart calls from threads that need not belong to the JVM. A local frame is
// required even on already-attached threads since there is no Java caller.
struct Env {
    JNIEnv* env = nullptr;
    bool attached = false;
    bool framed = false;

    Env() {
        JavaVM* machine = vm.load();
        if (!machine) return;
        jint result = machine->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        if (result == JNI_EDETACHED) {
            if (machine->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
            attached = true;
        } else if (result != JNI_OK) {
            return;
        }
        framed = env->PushLocalFrame(16) == JNI_OK;
    }
    ~Env() {
        if (env && env->ExceptionCheck()) env->ExceptionClear();
        if (framed) env->PopLocalFrame(nullptr);
        if (attached) vm.load()->DetachCurrentThread();
    }
};

jbyteArray bytes(JNIEnv* env, const uint8_t* data, int32_t len) {
    if (len < 0 || (len && !data)) return nullptr;
    auto array = env->NewByteArray(len);
    if (array && len) env->SetByteArrayRegion(array, 0, len, reinterpret_cast<const jbyte*>(data));
    return array;
}

// NewStringUTF expects modified UTF-8. Decode the caller's standard UTF-8 explicitly.
jstring string(JNIEnv* env, const char* value) {
    if (!value || env->ExceptionCheck()) return nullptr;
    // Service identifiers and scope UUIDs normally only contain ASCII.
    const auto* cursor = reinterpret_cast<const unsigned char*>(value);
    while (*cursor && *cursor < 0x80) ++cursor;
    if (!*cursor) return env->NewStringUTF(value);
    auto size = strlen(value);
    if (size > INT32_MAX) return nullptr;
    auto data = bytes(env, reinterpret_cast<const uint8_t*>(value), static_cast<int32_t>(size));
    if (!data || env->ExceptionCheck()) return nullptr;
    auto cls = env->FindClass("java/lang/String");
    if (!cls) return nullptr;
    auto ctor = env->GetMethodID(cls, "<init>", "([BLjava/lang/String;)V");
    if (!ctor) return nullptr;
    auto encoding = env->NewStringUTF("UTF-8");
    if (!encoding) return nullptr;
    return static_cast<jstring>(env->NewObject(cls, ctor, data, encoding));
}

struct Args {
    jstring scope, service, method;
    jbyteArray payload;
    Args(JNIEnv* e, const char* s, const char* v, const char* m, const uint8_t* p, int32_t n)
        : scope(string(e, s)), service(string(e, v)), method(string(e, m)),
          payload(e->ExceptionCheck() ? nullptr : bytes(e, p, n)) {}
    bool valid(JNIEnv* e) const { return scope && service && method && payload && !e->ExceptionCheck(); }
};

uint8_t* copyResult(JNIEnv* env, jbyteArray array, int32_t* len, int32_t* status) {
    auto n = env->GetArrayLength(array);
    if (!n) return nullptr;
    auto result = static_cast<uint8_t*>(malloc(n));
    if (result) {
        env->GetByteArrayRegion(array, 0, n, reinterpret_cast<jbyte*>(result));
        if (!env->ExceptionCheck()) {
            *len = n;
            return result;
        }
        env->ExceptionClear();
        free(result);
    }
    *status = internalError;
    return nullptr;
}
} // namespace

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* machine, void*) {
    JNIEnv* e;
    if (machine->GetEnv(reinterpret_cast<void**>(&e), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    auto cls = e->FindClass("com/nativerpc/connection/NativeRPCFFIRuntime");
    if (cls) runtime = static_cast<jclass>(e->NewGlobalRef(cls));
    if (runtime &&
        (openMethod = e->GetStaticMethodID(runtime, "open", "(Ljava/lang/String;)Ljava/lang/String;")) &&
        (closeMethod = e->GetStaticMethodID(runtime, "close", "(Ljava/lang/String;)V")) &&
        (syncMethod = e->GetStaticMethodID(runtime, "callSyncForJNI", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[B[I)[B")) &&
        (asyncMethod = e->GetStaticMethodID(runtime, "callBinaryAsync", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[BJJ)V"))) {
        vm.store(machine);
        return JNI_VERSION_1_6;
    }
    if (e->ExceptionCheck()) e->ExceptionClear();
    if (runtime) e->DeleteGlobalRef(runtime);
    return JNI_ERR;
}

NRPC_EXPORT char* nrpc_ffi_open(const char* csv) {
    Env frame;
    if (!frame.framed) return nullptr;
    auto e = frame.env;
    auto names = string(e, csv);
    if (csv && !names) return nullptr;
    auto id = static_cast<jstring>(e->CallStaticObjectMethod(runtime, openMethod, names));
    if (e->ExceptionCheck() || !id) return nullptr;
    const char* uuid = e->GetStringUTFChars(id, nullptr);
    if (!uuid) return nullptr;
    char* result = strdup(uuid);
    e->ReleaseStringUTFChars(id, uuid);
    if (!result) e->CallStaticVoidMethod(runtime, closeMethod, id);
    return result;
}

NRPC_EXPORT uint8_t* nrpc_ffi_call_binary_sync(const char* scope, const char* service, const char* method,
        const uint8_t* data, int32_t size, int32_t* len, int32_t* status) {
    if (!len || !status) return nullptr;
    *len = 0;
    *status = internalError;
    Env frame;
    if (!frame.framed) return nullptr;
    auto e = frame.env;
    Args args(e, scope, service, method, data, size);
    if (!args.valid(e)) return nullptr;
    auto code = e->NewIntArray(1);
    if (!code) return nullptr;
    auto result = static_cast<jbyteArray>(e->CallStaticObjectMethod(runtime, syncMethod,
        args.scope, args.service, args.method, args.payload, code));
    if (e->ExceptionCheck() || !result) return nullptr;
    e->GetIntArrayRegion(code, 0, 1, status);
    return copyResult(e, result, len, status);
}

NRPC_EXPORT void nrpc_ffi_call_binary_async(const char* scope, const char* service, const char* method,
        const uint8_t* data, int32_t size, int64_t requestId, Callback callback) {
    if (!callback) return;
    Env frame;
    if (frame.framed) {
        auto e = frame.env;
        Args args(e, scope, service, method, data, size);
        if (args.valid(e)) {
            e->CallStaticVoidMethod(runtime, asyncMethod, args.scope, args.service, args.method, args.payload,
                                    static_cast<jlong>(requestId), reinterpret_cast<jlong>(callback));
            if (!e->ExceptionCheck()) return;
        }
    }
    callback(requestId, internalError, nullptr, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nativerpc_connection_NativeRPCFFIRuntime_nativeInvokeAsyncCallback(
        JNIEnv* e, jclass, jlong pointer, jlong id, jint status, jbyteArray data) {
    int32_t len = 0;
    auto result = copyResult(e, data, &len, &status);
    reinterpret_cast<Callback>(pointer)(id, status, result, len);
}

NRPC_EXPORT void nrpc_ffi_close(const char* scope) {
    Env frame;
    if (!frame.framed) return;
    auto id = string(frame.env, scope);
    if (id) frame.env->CallStaticVoidMethod(runtime, closeMethod, id);
}

NRPC_EXPORT void nrpc_ffi_free(uint8_t* ptr) { free(ptr); }
NRPC_EXPORT void nrpc_ffi_free_cstr(char* ptr) { free(ptr); }
