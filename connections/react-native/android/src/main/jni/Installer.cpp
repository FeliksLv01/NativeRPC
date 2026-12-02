#include "NativeRPCJSI.h"
#include NRPC_SCHEMA_HEADER
#include <ReactCommon/BindingsInstallerHolder.h>
#include <fbjni/fbjni.h>

namespace {
namespace jni = facebook::jni;
using facebook::react::BindingsInstallerHolder;

class Module : public jni::JavaClass<Module> {
 public:
  static constexpr auto kJavaDescriptor = "Lcom/nativerpc/react/BinaryNativeRPCModule;";
  static jni::local_ref<BindingsInstallerHolder::javaobject> installer(jni::alias_ref<Module>) {
    return BindingsInstallerHolder::newObjectCxxArgs([](facebook::jsi::Runtime &rt,
        const std::shared_ptr<facebook::react::CallInvoker> &invoker) {
      nativerpc::installNativeRPCBinary(rt, invoker, nativerpc::generated::registry());
    });
  }
};
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *) {
  return jni::initialize(vm, [] {
    Module::javaClassLocal()->registerNatives({makeNativeMethod("getBindingsInstaller", Module::installer)});
  });
}
