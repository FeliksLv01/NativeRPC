import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';

import 'package:native_rpc_flutter/native_rpc_flutter.dart';

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('counter RPC increment and reset round-trip', (WidgetTester tester) async {
    expect(await NativeRPC.call<int>('counter.sum', [2, 3]), 5);
    await NativeRPC.call<num>('counter.reset');
    final subscribed = Completer<void>();
    NativeRPCClient.onCall = (method, path) {
      if (method != 'rpc.subscribe' || path != 'counter.countChanged') return null;
      return (error, _, _) => error == null ? subscribed.complete() : subscribed.completeError(error);
    };
    addTearDown(() => NativeRPCClient.onCall = null);
    final event = NativeRPC.events('counter.countChanged').first;
    await subscribed.future.timeout(const Duration(seconds: 10));
    final incremented = await NativeRPC.call<num>('counter.increment');
    expect(incremented.toInt(), 1);
    expect(await event.timeout(const Duration(seconds: 10)), {'count': 1});
  });

  testWidgets('binary counter calls through FFI', (WidgetTester tester) async {
    expect(NativeRPCFFIClient.isAvailable, isTrue);
    final client = NativeRPCFFIClient.tryCreate()!;
    addTearDown(client.dispose);
    expect(NativeRPCBinaryReader(client.callBinarySync('counter', 'getVersion')).readString(), '1');
    final args = NativeRPCBinaryWriter()
      ..writeInt32(2)
      ..writeInt32(3);
    expect(NativeRPCBinaryReader(client.callBinarySync('counter', 'sum', args.toBytes())).readInt64(), 5);
    final bytes = await client.callBinaryAsync('counter', 'getVersion').timeout(const Duration(seconds: 10));
    expect(NativeRPCBinaryReader(bytes).readString(), '1');
  });

  testWidgets('shared FFI and channel use one counter and one event stream', (tester) async {
    await NativeRPC.dispose();
    final ffi = NativeRPCFFIClient.shared!;
    final subscribed = Completer<void>();
    NativeRPCClient.onCall = (method, path) {
      if (method != 'rpc.subscribe' || path != 'counter.countChanged') return null;
      return (error, _, _) => error == null ? subscribed.complete() : subscribed.completeError(error);
    };
    addTearDown(() => NativeRPCClient.onCall = null);
    final event = NativeRPC.events('counter.countChanged').first;
    await subscribed.future.timeout(const Duration(seconds: 10));
    final bytes = await ffi.callBinaryAsync('counter', 'increment').timeout(const Duration(seconds: 10));
    expect(NativeRPCBinaryReader(bytes).readInt64(), 1);
    expect(await event.timeout(const Duration(seconds: 10)), {'count': 1});
    expect(await NativeRPC.call<num>('counter.increment'), 2);
    await NativeRPC.dispose();
    expect(ffi.isOpen, isFalse);
    expect(await NativeRPC.call<num>('counter.getValue'), 0);
    await NativeRPC.dispose();
  });

  testWidgets('sync-first shared session is released when FFI closes first', (tester) async {
    await NativeRPC.dispose();
    final ffi = NativeRPCFFIClient.shared!;
    expect(NativeRPCBinaryReader(ffi.callBinarySync('counter', 'getVersion')).readString(), '1');
    expect(await NativeRPC.call<num>('counter.increment'), 1);
    final client = NativeRPCClient.shared;
    ffi.dispose();
    expect(ffi.isOpen, isFalse);
    expect(NativeRPCClient.shared, isNot(same(client)));
    expect(await NativeRPC.call<num>('counter.getValue'), 0);
    await NativeRPC.dispose();
  });
}
