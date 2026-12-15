#include "NativeRPCJSI.h"
#include <cmath>

namespace nativerpc {
namespace jsi = facebook::jsi;
using Kind = TypeKind;

static size_t minimumBytes(const TypeDesc &type, size_t depth) {
  checkDepth(depth);
  switch (type.kind) {
    case Kind::Void: return 0;
    case Kind::Optional: case Kind::Bool: return 1;
    case Kind::Int64: case Kind::Double: return 8;
    case Kind::Arguments: case Kind::Object: {
      size_t size = 0;
      for (size_t i = 0; i < type.object->count; ++i)
        size += minimumBytes(*type.object->fields[i].type, depth + 1);
      return size;
    }
    default: return 4;
  }
}

void encodeJSIValue(jsi::Runtime &rt, BinaryWriter &writer, const TypeDesc &type, const jsi::Value &value, size_t depth) {
  checkDepth(depth);
  switch (type.kind) {
    case Kind::Void:
      if (!value.isUndefined() && !value.isNull()) throw std::invalid_argument("Expected empty RPC argument");
      return;
    case Kind::Optional:
      writer.writeBool(!value.isUndefined() && !value.isNull());
      if (!value.isUndefined() && !value.isNull()) encodeJSIValue(rt, writer, *type.element, value, depth + 1);
      return;
    case Kind::Bool: writer.writeBool(value.asBool()); return;
    case Kind::Double: writer.writeDouble(value.asNumber()); return;
    case Kind::Int32: {
      double n = value.asNumber();
      if (std::trunc(n) != n || n < INT32_MIN || n > INT32_MAX) throw std::invalid_argument("Expected int32");
      writer.writeInt32(static_cast<int32_t>(n));
      return;
    }
    case Kind::Int64: writer.writeInt64(value.asBigInt(rt).asInt64(rt)); return;
    case Kind::String: case Kind::Enum: {
      auto text = value.asString(rt).utf8(rt);
      if (type.enumeration) type.enumeration->validate(text);
      writer.writeString(text);
      return;
    }
    case Kind::Bytes: {
      auto obj = value.asObject(rt);
      if (!obj.isArrayBuffer(rt)) throw std::invalid_argument("Expected ArrayBuffer");
      auto buffer = obj.getArrayBuffer(rt);
      writer.writeBytes(buffer.data(rt), buffer.size(rt));
      return;
    }
    case Kind::Array: {
      auto array = value.asObject(rt).asArray(rt);
      auto count = array.size(rt);
      writer.writeCount(count);
      for (size_t i = 0; i < count; ++i)
        encodeJSIValue(rt, writer, *type.element, array.getValueAtIndex(rt, i), depth + 1);
      return;
    }
    case Kind::Arguments: {
      auto args = value.asObject(rt).asArray(rt);
      if (args.size(rt) != type.object->count) throw std::invalid_argument("Wrong argument count");
      for (size_t i = 0; i < type.object->count; ++i)
        encodeJSIValue(rt, writer, *type.object->fields[i].type, args.getValueAtIndex(rt, i), depth + 1);
      return;
    }
    case Kind::Object: {
      auto object = value.asObject(rt);
      if (object.isArray(rt) || object.isFunction(rt)) throw std::invalid_argument("Expected RPC object");
      for (size_t i = 0; i < type.object->count; ++i) {
        const auto &field = type.object->fields[i];
        encodeJSIValue(rt, writer, *field.type, object.getProperty(rt, field.name), depth + 1);
      }
      return;
    }
  }
}

jsi::Value decodeJSIValue(jsi::Runtime &rt, BinaryReader &reader, const TypeDesc &type, size_t depth) {
  checkDepth(depth);
  switch (type.kind) {
    case Kind::Void: return jsi::Value::undefined();
    case Kind::Optional:
      return reader.readBool() ? decodeJSIValue(rt, reader, *type.element, depth + 1) : jsi::Value::null();
    case Kind::Bool: return reader.readBool();
    case Kind::Double: return reader.readDouble();
    case Kind::Int32: return reader.readInt32();
    case Kind::Int64: return jsi::BigInt::fromInt64(rt, reader.readInt64());
    case Kind::String: case Kind::Enum: {
      auto text = reader.readString();
      if (type.enumeration) type.enumeration->validate(text);
      return jsi::String::createFromUtf8(rt, std::string(text));
    }
    case Kind::Bytes: {
      auto bytes = reader.readBytes();
      auto ctor = rt.global().getPropertyAsFunction(rt, "ArrayBuffer");
      auto obj = ctor.callAsConstructor(rt, static_cast<double>(bytes.size())).asObject(rt);
      if (!obj.isArrayBuffer(rt)) throw std::invalid_argument("Invalid ArrayBuffer constructor");
      auto buffer = obj.getArrayBuffer(rt);
      if (buffer.size(rt) != bytes.size()) throw std::invalid_argument("Invalid ArrayBuffer size");
      if (!bytes.empty()) std::memcpy(buffer.data(rt), bytes.data(), bytes.size());
      return buffer;
    }
    case Kind::Array: {
      size_t count = reader.readCount(minimumBytes(*type.element, depth + 1));
      jsi::Array array(rt, count);
      for (size_t i = 0; i < count; ++i)
        array.setValueAtIndex(rt, i, decodeJSIValue(rt, reader, *type.element, depth + 1));
      return array;
    }
    case Kind::Arguments: throw std::invalid_argument("Arguments cannot be an RPC result");
    case Kind::Object: {
      jsi::Object obj(rt);
      for (size_t i = 0; i < type.object->count; ++i) {
        const auto &field = type.object->fields[i];
        obj.setProperty(rt, field.name, decodeJSIValue(rt, reader, *field.type, depth + 1));
      }
      return obj;
    }
  }
  throw std::invalid_argument("Unknown RPC type");
}
} // namespace nativerpc
