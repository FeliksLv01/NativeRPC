import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:native_rpc_flutter/native_rpc_flutter.dart';

void main() {
  group('NativeRPCBinaryCodec', () {
    test('rejects overflowing positional integers before writing bytes', () {
      final writer = NativeRPCBinaryWriter();
      expect(() => writer.writeInt32(0x80000000), throwsRangeError);
      expect(() => writer.writeInt32(-0x80000001), throwsRangeError);
      expect(writer.toBytes(), isEmpty);
      writer.writeInt32(-0x80000000);
      writer.writeInt32(0x7fffffff);
      final reader = NativeRPCBinaryReader(writer.toBytes());
      expect(reader.readInt32(), -0x80000000);
      expect(reader.readInt32(), 0x7fffffff);
    });

    test('roundtrips all primitives, UTF-8 strings, optionals, and lists', () {
      final writer = NativeRPCBinaryWriter(16);
      writer.writeBool(true);
      writer.writeBool(false);
      writer.writeInt32(-42);
      writer.writeInt64(9007199254740991);
      writer.writeDouble(3.141592653589793);
      writer.writeString('NativeRPC 高性能 🚀');
      writer.writeString('');
      writer.writeBytes(Uint8List.fromList([0, 1, 127, 255]));
      writer.writeDoubleList([1.5, -2.25, 0.0, 99.75]);
      writer.writeList(['a', '中文', 'c'], (item, w) => w.writeString(item));
      writer.writeOptional<String>(null, (v, w) => w.writeString(v));
      writer.writeOptional<String>('present', (v, w) => w.writeString(v));

      final bytes = writer.toBytes();
      final reader = NativeRPCBinaryReader(bytes);

      expect(reader.readBool(), isTrue);
      expect(reader.readBool(), isFalse);
      expect(reader.readInt32(), -42);
      expect(reader.readInt64(), 9007199254740991);
      expect(reader.readDouble(), closeTo(3.141592653589793, 1e-12));
      expect(reader.readString(), 'NativeRPC 高性能 🚀');
      expect(reader.readString(), '');
      expect(reader.readBytes(), Uint8List.fromList([0, 1, 127, 255]));
      expect(reader.readDoubleList(), [1.5, -2.25, 0.0, 99.75]);
      expect(reader.readList((r) => r.readString()), ['a', '中文', 'c']);
      expect(reader.readOptional((r) => r.readString()), isNull);
      expect(reader.readOptional((r) => r.readString()), 'present');
      expect(reader.offset, bytes.length);
    });

    test('handles large dynamic buffer growth (128KB payload)', () {
      final large = Uint8List.fromList(List<int>.generate(128 * 1024, (i) => i & 0xFF));
      final writer = NativeRPCBinaryWriter();
      writer.writeString('chunk');
      writer.writeBytes(large);

      final reader = NativeRPCBinaryReader(writer.toBytes());
      expect(reader.readString(), 'chunk');
      expect(reader.readBytes(), large);
    });

    test('throws NativeRPCError(-32700) on truncated buffer', () {
      final reader = NativeRPCBinaryReader(Uint8List.fromList([1, 2]));
      expect(
        reader.readInt32,
        throwsA(isA<NativeRPCError>().having((e) => e.code, 'code', -32700)),
      );
    });
  });

  group('NativeRPCFFIClient', () {
    test('gracefully returns null when native FFI symbols are absent', () {
      expect(NativeRPCFFIClient.tryCreate(), isNull);
      expect(NativeRPCFFIClient.isAvailable, isFalse);
    });
  });
}
