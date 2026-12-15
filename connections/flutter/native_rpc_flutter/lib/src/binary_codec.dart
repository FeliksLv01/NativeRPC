import 'dart:convert';
import 'dart:typed_data';

import 'client.dart';

/// Bounds-checked little-endian positional binary reader matching NativeRPCKit's `NativeRPCBinaryReader`.
final class NativeRPCBinaryReader {
  NativeRPCBinaryReader(Uint8List bytes)
      : _bytes = bytes,
        _bd = ByteData.sublistView(bytes);

  final Uint8List _bytes;
  final ByteData _bd;
  int _offset = 0;

  int get offset => _offset;
  int get length => _bytes.length;

  void _ensure(int count) {
    if (count < 0 || _offset + count > _bytes.length) {
      throw NativeRPCError(
        -32700,
        'Binary payload truncated: need $count bytes at offset $_offset (total ${_bytes.length})',
      );
    }
  }

  int readUInt8() {
    _ensure(1);
    return _bytes[_offset++];
  }

  bool readBool() => readUInt8() != 0;

  int readInt32() {
    _ensure(4);
    final value = _bd.getInt32(_offset, Endian.little);
    _offset += 4;
    return value;
  }

  int readInt64() {
    _ensure(8);
    final value = _bd.getInt64(_offset, Endian.little);
    _offset += 8;
    return value;
  }

  double readDouble() {
    _ensure(8);
    final value = _bd.getFloat64(_offset, Endian.little);
    _offset += 8;
    return value;
  }

  String readString() {
    final byteLen = readInt32();
    if (byteLen == 0) return '';
    _ensure(byteLen);
    final value = utf8.decode(Uint8List.sublistView(_bytes, _offset, _offset + byteLen));
    _offset += byteLen;
    return value;
  }

  Uint8List readBytes() {
    final byteLen = readInt32();
    if (byteLen == 0) return Uint8List(0);
    _ensure(byteLen);
    final copy = Uint8List.fromList(Uint8List.sublistView(_bytes, _offset, _offset + byteLen));
    _offset += byteLen;
    return copy;
  }

  List<double> readDoubleList() {
    final count = readInt32();
    if (count == 0) return <double>[];
    final byteLen = count * 8;
    _ensure(byteLen);
    final list = Float64List(count);
    for (var i = 0; i < count; i++) {
      list[i] = _bd.getFloat64(_offset, Endian.little);
      _offset += 8;
    }
    return list;
  }

  List<T> readList<T>(T Function(NativeRPCBinaryReader reader) readElement) {
    final count = readInt32();
    if (count == 0) return <T>[];
    return List<T>.generate(count, (_) => readElement(this), growable: false);
  }

  T? readOptional<T>(T Function(NativeRPCBinaryReader reader) readValue) {
    if (!readBool()) return null;
    return readValue(this);
  }
}

/// Little-endian positional binary writer matching NativeRPCKit's `NativeRPCBinaryWriter`.
final class NativeRPCBinaryWriter {
  NativeRPCBinaryWriter([int initialCapacity = 128])
      : _buffer = Uint8List(initialCapacity < 16 ? 16 : initialCapacity) {
    _bd = ByteData.sublistView(_buffer);
  }

  Uint8List _buffer;
  late ByteData _bd;
  int _offset = 0;

  void _ensureCapacity(int additional) {
    final required = _offset + additional;
    if (required <= _buffer.length) return;
    var nextSize = _buffer.length * 2;
    while (nextSize < required) {
      nextSize *= 2;
    }
    final next = Uint8List(nextSize);
    next.setRange(0, _offset, _buffer);
    _buffer = next;
    _bd = ByteData.sublistView(_buffer);
  }

  Uint8List toBytes() => Uint8List.sublistView(_buffer, 0, _offset);

  void writeUInt8(int value) {
    _ensureCapacity(1);
    _buffer[_offset++] = value & 0xFF;
  }

  void writeBool(bool value) => writeUInt8(value ? 1 : 0);

  void writeInt32(int value) {
    RangeError.checkValueInInterval(value, -0x80000000, 0x7fffffff, 'value');
    _ensureCapacity(4);
    _bd.setInt32(_offset, value, Endian.little);
    _offset += 4;
  }

  void writeInt64(int value) {
    _ensureCapacity(8);
    _bd.setInt64(_offset, value, Endian.little);
    _offset += 8;
  }

  void writeDouble(double value) {
    _ensureCapacity(8);
    _bd.setFloat64(_offset, value, Endian.little);
    _offset += 8;
  }

  void writeString(String value) {
    final encoded = utf8.encode(value);
    writeInt32(encoded.length);
    if (encoded.isEmpty) return;
    _ensureCapacity(encoded.length);
    _buffer.setRange(_offset, _offset + encoded.length, encoded);
    _offset += encoded.length;
  }

  void writeBytes(Uint8List value) {
    writeInt32(value.length);
    if (value.isEmpty) return;
    _ensureCapacity(value.length);
    _buffer.setRange(_offset, _offset + value.length, value);
    _offset += value.length;
  }

  void writeDoubleList(List<double> values) {
    writeInt32(values.length);
    if (values.isEmpty) return;
    final byteLen = values.length * 8;
    _ensureCapacity(byteLen);
    for (var i = 0; i < values.length; i++) {
      _bd.setFloat64(_offset, values[i], Endian.little);
      _offset += 8;
    }
  }

  void writeList<T>(List<T> values, void Function(T element, NativeRPCBinaryWriter writer) writeElement) {
    writeInt32(values.length);
    for (final element in values) {
      writeElement(element, this);
    }
  }

  void writeOptional<T>(T? value, void Function(T value, NativeRPCBinaryWriter writer) writeValue) {
    if (value == null) {
      writeBool(false);
    } else {
      writeBool(true);
      writeValue(value, this);
    }
  }
}
