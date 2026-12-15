#pragma once
#include <algorithm>
#include <array>
#include <cstdint>
#include <stdexcept>
#include <string_view>
#include <unordered_map>

namespace nativerpc {
enum class TypeKind { Void, Bool, Int32, Int64, Double, String, Bytes, Array, Optional, Enum, Object, Arguments };
struct TypeDesc;
struct FieldDesc { const char *name; const TypeDesc *type; };
struct ObjectDesc { const FieldDesc *fields; size_t count; };
struct EnumDesc {
  const std::string_view *values;
  size_t count;
  void validate(std::string_view value) const {
    if (!count || std::find(values, values + count, value) == values + count)
      throw std::invalid_argument("Unknown enum literal");
  }
};
struct TypeDesc {
  TypeKind kind;
  const TypeDesc *element = nullptr;
  const ObjectDesc *object = nullptr;
  const EnumDesc *enumeration = nullptr;
};
struct MethodDesc {
  std::string_view qualifiedName;
  const TypeDesc *params;
  const TypeDesc *result;
  uint64_t layoutHash;
  bool synchronous;
};
// All referenced descriptors and names have static storage in the generated header.
class SchemaRegistry {
 public:
  template<size_t N> explicit SchemaRegistry(const std::array<MethodDesc, N> &methods) {
    for (const auto &method : methods)
      if (!index_.emplace(method.qualifiedName, &method).second)
        throw std::invalid_argument("Duplicate RPC method");
  }
  const MethodDesc *find(std::string_view name) const {
    auto it = index_.find(name);
    return it == index_.end() ? nullptr : it->second;
  }
 private:
  std::unordered_map<std::string_view, const MethodDesc *> index_;
};
} // namespace nativerpc
