import 'dart:async';
import 'package:flutter_test/flutter_test.dart';
import 'package:native_rpc_flutter/native_rpc_flutter.dart';
import 'support/fake_native.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late FakeNative native;
  late NativeRPCClient rpc;
  setUp(() {
    native = FakeNative()..install();
    rpc = NativeRPCClient(timeout: const Duration(milliseconds: 100));
  });
  tearDown(() async {
    await rpc.dispose();
    native.uninstall();
  });

  test('positional arguments keep order and use the existing request envelope', () async {
    native.result = (request) => request['params'];
    expect(await rpc.call('sample.echo', ['a', 2, true]), ['a', 2, true]);
    await expectLater(rpc.call('sample.echo', 2), throwsA(isA<NativeRPCError>().having((e) => e.code, 'code', -32602)));
    expect(native.requests, hasLength(1));
  });

  test('concurrent requests correlate responses by id, including null result', () async {
    native.respond = false;
    final first = rpc.call('sample.first');
    final second = rpc.call('sample.second');
    await pumpEventQueue();
    expect(native.resets, 1);
    await native.send({'id': native.requests[1]['id'], 'result': 2});
    await native.send({'id': native.requests[0]['id'], 'result': null});
    expect(await second, 2);
    expect(await first, null);
  });

  test('structured native errors preserve code, message and data', () async {
    native.respond = false;
    final call = rpc.call('sample.missing');
    final assertion =
        expectLater(call, throwsA(isA<NativeRPCError>().having((e) => e.code, 'code', -32601).having((e) => e.data, 'data', {'key': 1})));
    await pumpEventQueue();
    await native.send({
      'id': native.requests.single['id'],
      'error': {
        'code': -32601,
        'message': 'Missing',
        'data': {'key': 1}
      }
    });
    await assertion;
  });

  test('timeout releases request and ignores late reply', () async {
    native.respond = false;
    await expectLater(rpc.call('sample.slow'), throwsA(isA<NativeRPCError>().having((e) => e.code, 'code', -32003)));
    await native.send({'id': native.requests.single['id'], 'result': 99});
    native.respond = true;
    native.result = (_) => 7;
    expect(await rpc.call('sample.fast'), 7);
  });

  test('malformed error ends the associated pending request', () async {
    native.respond = false;
    final call = rpc.call('sample.bad');
    final assertion = expectLater(call, throwsA(isA<NativeRPCError>().having((e) => e.code, 'code', -32700)));
    await pumpEventQueue();
    await native.send({
      'id': native.requests.single['id'],
      'error': {'code': 'wrong'}
    });
    await assertion;
  });

  test('dispose fails pending and future calls explicitly', () async {
    native.respond = false;
    final call = rpc.call('sample.pending');
    final assertion = expectLater(call, throwsA(isA<NativeRPCError>().having((e) => e.code, 'code', -32004)));
    await pumpEventQueue();
    await rpc.dispose();
    await assertion;
    await expectLater(rpc.call('sample.closed'), throwsA(isA<NativeRPCError>()));
  });

  test('native detach fails pending calls', () async {
    native.respond = false;
    final call = rpc.call('sample.pending');
    final assertion = expectLater(call, throwsA(isA<NativeRPCError>().having((e) => e.code, 'code', -32004)));
    await pumpEventQueue();
    await native.send({'control': 'closed'});
    await assertion;
  });

  test('two listeners share subscription and cancel after delayed subscribe', () async {
    final gate = Completer<void>();
    native.beforeResult = (request) async {
      if (request['method'] == 'rpc.subscribe') await gate.future;
    };
    final received = <Object?>[];
    final stream = rpc.events('sample.changed');
    final first = stream.listen(received.add);
    final second = stream.listen(received.add);
    await pumpEventQueue();
    await native.send({'method': 'sample.changed', 'params': 1});
    await first.cancel();
    await second.cancel();
    gate.complete();
    await pumpEventQueue();
    expect(received, [1, 1]);
    expect(native.requests.map((r) => r['method']), ['rpc.subscribe', 'rpc.unsubscribe']);
    final third = stream.listen(received.add);
    await pumpEventQueue();
    await third.cancel();
    await pumpEventQueue();
    expect(native.requests.map((r) => r['method']), ['rpc.subscribe', 'rpc.unsubscribe', 'rpc.subscribe', 'rpc.unsubscribe']);
  });

  test('failed handshake is retried by the next explicit call and successful ready is shared', () async {
    native.onReset = () => native.resets == 1 ? 'unavailable' : 'ready';
    await expectLater(rpc.call('sample.first'), throwsA(isA<NativeRPCError>()));
    expect(native.requests, isEmpty);
    native.result = (_) => 42;
    expect(await rpc.call('sample.retry'), 42);
    expect(await rpc.call('sample.next'), 42);
    expect(native.resets, 2);
    expect(native.requests.map((request) => request['method']), ['sample.retry', 'sample.next']);
  });

  test('handshake transport exceptions do not poison later calls', () async {
    native.onReset = () {
      if (native.resets == 1) throw StateError('temporary transport error');
      return 'ready';
    };
    await expectLater(rpc.call('sample.first'), throwsA(isA<StateError>()));
    native.result = (_) => 8;
    expect(await rpc.call('sample.retry'), 8);
    expect(native.resets, 2);
  });

  test('late reply to a timed out handshake does not replace the new ready attempt', () async {
    final gate = Completer<String>();
    addTearDown(() {
      if (!gate.isCompleted) gate.complete('ready');
    });
    native.onReset = () async => native.resets == 1 ? await gate.future : 'ready';
    await expectLater(rpc.call('sample.first'), throwsA(isA<TimeoutException>()));
    native.result = (_) => 9;
    expect(await rpc.call('sample.retry'), 9);
    gate.complete('ready');
    await pumpEventQueue();
    expect(await rpc.call('sample.next'), 9);
    expect(native.resets, 2);
  });

  test('timed out subscribe closes native producers before cancellation and ignores late reply', () async {
    final gate = Completer<void>();
    addTearDown(() {
      if (!gate.isCompleted) gate.complete();
    });
    native.beforeResult = (request) async {
      if (request['method'] == 'rpc.subscribe') await gate.future;
    };
    final failure = Completer<Object>();
    final subscription = rpc.events('sample.changed').listen((_) {}, onError: (Object error) {
      failure.complete(error);
    });
    await pumpEventQueue();
    expect(native.subscriptions['sample.changed'], 1);
    expect(await failure.future, isA<NativeRPCError>().having((error) => error.code, 'code', -32003));
    await subscription.cancel();
    await pumpEventQueue();
    expect(native.closes, 1);
    expect(native.subscriptions, isEmpty);
    gate.complete();
    await pumpEventQueue();
    expect(native.subscriptions, isEmpty);
    await expectLater(rpc.call('sample.oldConnection'), throwsA(isA<NativeRPCError>()));
    final recovered = NativeRPCClient(timeout: const Duration(milliseconds: 100));
    try {
      native.result = (_) => 12;
      expect(await recovered.call('sample.newConnection'), 12);
      expect(native.resets, 2);
    } finally {
      await recovered.dispose();
    }
  });

  test('dispose still closes native state after a failed handshake', () async {
    native.onReset = () => 'unavailable';
    await expectLater(rpc.call('sample.first'), throwsA(isA<NativeRPCError>()));
    await rpc.dispose();
    expect(native.closes, 1);
  });
}
