import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';

import 'package:native_rpc_flutter/native_rpc_flutter.dart';

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('counter RPC increment and reset round-trip', (WidgetTester tester) async {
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
    final bytes = await client.callBinaryAsync('counter', 'getVersion').timeout(const Duration(seconds: 10));
    expect(NativeRPCBinaryReader(bytes).readString(), '1');
  });
}
