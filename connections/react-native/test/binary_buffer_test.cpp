#include "../cpp/NativeRPCBinaryBuffer.h"
#include "../cpp/NativeRPCSchema.h"
#include <cassert>
#include <cmath>
#ifdef NRPC_TEST_SCHEMA
#include "NativeRPCSchema.generated.hpp"
#endif

using namespace nativerpc;
template<class F> void mustFail(F action) {
  try { action(); } catch (const std::exception &) { return; }
  assert(false && "Expected binary validation failure");
}

int main() {
  // Same vectors as NativeRPCBinaryCodecTest on Android and NativeRPCBinaryFFITests on iOS.
  const std::vector<uint8_t> golden{
    1, 0, 0xfe, 0xff, 0xff, 0xff, 8, 7, 6, 5, 4, 3, 2, 1,
    0, 0, 0, 0, 0, 0, 0xf0, 0xbf,
    6, 0, 0, 0, 0xe4, 0xb8, 0xad, 0xe6, 0x96, 0x87,
    2, 0, 0, 0, 0, 0xff,
    2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xf0, 0x3f, 0, 0, 0, 0, 0, 0, 0, 0x80,
    2, 0, 0, 0, 0, 1, 3, 0, 0, 0, 1, 0, 0, 0, 'Y'
  };
  const uint8_t raw[]{0, 255};
  BinaryWriter w;
  w.writeBool(true); w.writeBool(false); w.writeInt32(-2); w.writeInt64(0x0102030405060708);
  w.writeDouble(-1); w.writeString("中文"); w.writeBytes(raw, 2);
  w.writeCount(2); w.writeDouble(1); w.writeDouble(-0.0);
  w.writeCount(2); w.writeBool(false); w.writeBool(true); w.writeInt32(3); w.writeString("Y");
  assert(w.bytes() == golden);

  BinaryReader r(golden.data(), golden.size());
  assert(r.readBool() && !r.readBool());
  assert(r.readInt32() == -2 && r.readInt64() == 0x0102030405060708);
  assert(r.readDouble() == -1 && r.readString() == "中文");
  assert(r.readBytes() == std::string_view(reinterpret_cast<const char *>(raw), 2));
  assert(r.readCount(8) == 2 && r.readDouble() == 1 && std::signbit(r.readDouble()));
  assert(r.readCount(1) == 2 && !r.readBool() && r.readBool() && r.readInt32() == 3);
  const std::string_view choices[]{"Y", "N"};
  EnumDesc enumeration{choices, 2};
  enumeration.validate(r.readString());
  r.finish();
  mustFail([&] { enumeration.validate("Z"); });
  mustFail([&] { r.readBool(); });
  const uint8_t invalid[]{255, 255, 255, 255};
  mustFail([&] { BinaryReader(invalid, 4).readBytes(); });
  mustFail([&] { BinaryReader(invalid, 4).readBool(); });
  mustFail([&] { BinaryReader(invalid, 1).finish(); });
  const uint8_t truncated[]{2, 0, 0, 0, 65};
  mustFail([&] { BinaryReader(truncated, 5).readString(); });
  mustFail([&] { BinaryReader(truncated, 5).readCount(8); });
  mustFail([] { checkDepth(65); });

#ifdef NRPC_TEST_SCHEMA
  const auto &schema = generated::registry();
  const auto *method = schema.find("sample.fetch");
  assert(method && !method->synchronous && method->layoutHash);
  assert(schema.find("sample.version")->synchronous);
  const auto *sum = schema.find("sample.sum");
  assert(sum && sum->synchronous && sum->params->kind == TypeKind::Arguments);
  assert(sum->params->object->count == 2);
  assert(sum->params->object->fields[1].type->kind == TypeKind::Double);
  assert(!schema.find("sample.changed"));
  auto fields = method->result->object->fields;
  assert(std::string_view(fields[0].name) == "name");
  assert(fields[1].type->kind == TypeKind::Enum);
  fields[1].type->enumeration->validate("paused");
  assert(fields[2].type->kind == TypeKind::Array && fields[2].type->element == fields[0].type);
  assert(fields[3].type->kind == TypeKind::Optional && fields[3].type->element == fields[0].type);
#endif
}
