import 'dart:async';
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:native_rpc_flutter/native_rpc_flutter.dart';

import 'support/fake_native.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('user wait does not change concurrent or later RPC deadlines', (tester) async {
    final native = FakeNative()..respond = false;
    native.install();
    final rpc = NativeRPCClient();
    try {
      Object? chosen;
      Object? normalFailure;
      final selection = NativeRPCClient.waitForUser(() => rpc.call('sample.pick')).then((value) {
        chosen = value;
      });
      final normal = rpc.call('sample.load').then<void>((_) {}, onError: (Object error) {
        normalFailure = error;
      });
      await tester.pump();
      await tester.pump(const Duration(seconds: 31));
      await normal;
      expect(normalFailure, isA<NativeRPCError>().having((e) => e.code, 'code', -32003));
      expect(chosen, isNull);
      await native.send({'id': native.requests.first['id'], 'result': 'selected'});
      await selection;
      expect(chosen, 'selected');

      Object? laterFailure;
      final later = rpc.call('sample.later').then<void>((_) {}, onError: (Object error) {
        laterFailure = error;
      });
      await tester.pump();
      await tester.pump(const Duration(seconds: 31));
      await later;
      expect(laterFailure, isA<NativeRPCError>().having((e) => e.code, 'code', -32003));
    } finally {
      await rpc.dispose();
      native.uninstall();
    }
  });

  for (final nativeClose in [true, false]) {
    testWidgets('user wait ends on ${nativeClose ? 'native detach' : 'dispose'}', (tester) async {
      final native = FakeNative()..respond = false;
      native.install();
      final rpc = NativeRPCClient();
      try {
        Object? failure;
        final selection = NativeRPCClient.waitForUser(() => rpc.call('sample.pick')).then<void>((_) {}, onError: (Object error) {
          failure = error;
        });
        await tester.pump();
        await tester.pump(const Duration(minutes: 2));
        expect(failure, isNull);
        final id = native.requests.single['id'];
        if (nativeClose) {
          await native.send({'control': 'closed'});
        } else {
          await rpc.dispose();
        }
        await selection;
        expect(failure, isA<NativeRPCError>().having((e) => e.code, 'code', -32004));
        await native.send({'id': id, 'result': 'late'});
      } finally {
        await rpc.dispose();
        native.uninstall();
      }
    });
  }

  for (final handshake in [true, false]) {
    testWidgets('user wait keeps ${handshake ? 'handshake' : 'acceptance'} timeout', (tester) async {
      final native = FakeNative();
      final stalled = Completer<String>();
      native.messenger.setMockDecodedMessageHandler<String>(native.channel, (data) async {
        final request = nativeRPCObject(jsonDecode(data!));
        if (request['control'] == 'close') return 'closed';
        if (request['control'] == 'reset') return handshake ? await stalled.future : 'ready';
        return stalled.future;
      });
      final rpc = NativeRPCClient();
      try {
        Object? failure;
        final selection = NativeRPCClient.waitForUser(() => rpc.call('sample.pick')).then<void>((_) {}, onError: (Object error) {
          failure = error;
        });
        await tester.pump();
        await tester.pump(const Duration(seconds: 31));
        await selection;
        expect(failure, isA<TimeoutException>());
      } finally {
        stalled.complete(handshake ? 'ready' : 'accepted');
        await rpc.dispose();
        native.uninstall();
      }
    });
  }
}
