#pragma once
#include <cstdint>
#include <cstring>
#include <limits>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

namespace nativerpc {
constexpr size_t maxBinaryBytes = 64 * 1024 * 1024;
constexpr size_t maxBinaryElements = 1 << 20;
inline void checkDepth(size_t depth) {
  if (depth > 64) throw std::length_error("Binary nesting limit exceeded");
}

class BinaryWriter {
 public:
  const std::vector<uint8_t> &bytes() const { return data_; }
  void writeBool(bool value) { writeBits(value, 1); }
  void writeInt32(int32_t value) { writeBits(static_cast<uint32_t>(value), 4); }
  void writeInt64(int64_t value) { writeBits(static_cast<uint64_t>(value), 8); }
  void writeDouble(double value) {
    static_assert(sizeof(double) == 8 && std::numeric_limits<double>::is_iec559);
    uint64_t bits;
    std::memcpy(&bits, &value, sizeof(bits));
    writeBits(bits, 8);
  }
  void writeCount(size_t count) {
    if (count > elementsLeft_) throw std::length_error("Binary array limit exceeded");
    elementsLeft_ -= count;
    writeInt32(static_cast<int32_t>(count));
  }
  void writeBytes(const uint8_t *data, size_t size) {
    checkSize(4);
    if (size > maxBinaryBytes - data_.size() - 4) throw std::length_error("Binary payload too large");
    if (size && !data) throw std::invalid_argument("Missing binary data");
    writeInt32(static_cast<int32_t>(size));
    if (size) data_.insert(data_.end(), data, data + size);
  }
  void writeString(std::string_view value) {
    writeBytes(reinterpret_cast<const uint8_t *>(value.data()), value.size());
  }
 private:
  std::vector<uint8_t> data_;
  size_t elementsLeft_ = maxBinaryElements;
  void checkSize(size_t size) const {
    if (size > maxBinaryBytes - data_.size()) throw std::length_error("Binary payload too large");
  }
  void writeBits(uint64_t bits, size_t width) {
    checkSize(width);
    for (size_t i = 0; i < width; ++i) data_.push_back(static_cast<uint8_t>(bits >> (8 * i)));
  }
};

class BinaryReader {
 public:
  BinaryReader(const uint8_t *data, size_t size) : data_(data), remaining_(size) {
    if ((!data && size) || size > maxBinaryBytes) throw std::invalid_argument("Invalid binary buffer");
  }
  bool readBool() {
    auto value = readBits(1);
    if (value > 1) throw std::invalid_argument("Invalid binary boolean");
    return value != 0;
  }
  int32_t readInt32() { return readScalar<int32_t, uint32_t>(); }
  int64_t readInt64() { return readScalar<int64_t, uint64_t>(); }
  double readDouble() { return readScalar<double, uint64_t>(); }
  size_t readCount(size_t minimumElementBytes) {
    size_t count = readLength();
    if (count > elementsLeft_ || (minimumElementBytes && count > remaining_ / minimumElementBytes))
      throw std::length_error("Invalid binary array length");
    elementsLeft_ -= count;
    return count;
  }
  std::string_view readBytes() {
    const size_t length = readLength();
    if (!length) return {};
    return {reinterpret_cast<const char *>(take(length)), length};
  }
  std::string_view readString() {
    auto bytes = readBytes();
    // Reject overlong forms, surrogate code points and values beyond U+10FFFF.
    for (size_t i = 0; i < bytes.size();) {
      unsigned lead = static_cast<uint8_t>(bytes[i++]);
      if (lead < 128) continue;
      if (lead < 0xc2 || lead > 0xf4) throw std::invalid_argument("Invalid UTF-8 lead byte");
      unsigned count = lead < 0xe0 ? 1 : lead < 0xf0 ? 2 : 3;
      if (count > bytes.size() - i) throw std::invalid_argument("Truncated UTF-8");
      unsigned next = static_cast<uint8_t>(bytes[i]);
      if ((lead == 0xe0 && next < 0xa0) || (lead == 0xed && next >= 0xa0) ||
          (lead == 0xf0 && next < 0x90) || (lead == 0xf4 && next >= 0x90))
        throw std::invalid_argument("Invalid UTF-8 code point");
      while (count--) if ((static_cast<uint8_t>(bytes[i++]) & 0xc0) != 0x80)
        throw std::invalid_argument("Invalid UTF-8 continuation");
    }
    return bytes;
  }
  void finish() const {
    if (remaining_) throw std::invalid_argument("Trailing binary payload bytes");
  }
 private:
  const uint8_t *data_;
  size_t remaining_;
  size_t elementsLeft_ = maxBinaryElements;
  const uint8_t *take(size_t count) {
    if (count > remaining_) throw std::out_of_range("Truncated binary payload");
    auto start = data_;
    data_ += count;
    remaining_ -= count;
    return start;
  }
  uint64_t readBits(size_t width) {
    const auto *p = take(width);
    uint64_t bits = 0;
    for (size_t i = 0; i < width; ++i) bits |= uint64_t(p[i]) << (8 * i);
    return bits;
  }
  template<class T, class U> T readScalar() {
    U bits = static_cast<U>(readBits(sizeof(U)));
    T value;
    std::memcpy(&value, &bits, sizeof(T));
    return value;
  }
  size_t readLength() {
    auto value = readInt32();
    if (value < 0) throw std::length_error("Negative binary length");
    return static_cast<size_t>(value);
  }
};
} // namespace nativerpc
