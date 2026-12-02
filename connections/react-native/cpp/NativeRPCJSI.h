#pragma once
#include "NativeRPCBinaryBuffer.h"
#include "NativeRPCSchema.h"
#include <ReactCommon/CallInvoker.h>
#include <jsi/jsi.h>

namespace nativerpc {
void encodeJSIValue(facebook::jsi::Runtime &, BinaryWriter &, const TypeDesc &, const facebook::jsi::Value &, size_t depth = 0);
facebook::jsi::Value decodeJSIValue(facebook::jsi::Runtime &, BinaryReader &, const TypeDesc &, size_t depth = 0);
// Invoke on the JS thread with the platform-specific, statically allocated registry.
void installNativeRPCBinary(facebook::jsi::Runtime &, std::shared_ptr<facebook::react::CallInvoker>, const SchemaRegistry &);
} // namespace nativerpc
