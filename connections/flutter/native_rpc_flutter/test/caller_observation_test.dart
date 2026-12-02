import 'dart:async';
import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:native_rpc_flutter/native_rpc_flutter.dart';

import 'support/fake_native.dart';

final class _Completion {
  _Completion(this.error, this.stage, this.reason);
  final Object? error;
  final String stage;
  final String? reason;
}

final class _Observation {
  _Observation(this.method, this.eventPath);
  final String method;
  final String? eventPath;
  final completions = <_Completion>[];
}

Future<Object> _failure(Future<Object?> call) async {
  try {
    await call;
  } catch (error) {
    return error;
  }
  throw StateError('Expected RPC failure');
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late FakeNative native;
  late NativeRPCClient rpc;
  late List<_Observation> observations;

  setUp(() {
    native = FakeNative()..install();
    rpc = NativeRPCClient(timeout: const Duration(milliseconds: 100));
    observations = [];
    NativeRPCClient.onCall = (method, eventPath) {
      final observation = _Observation(method, eventPath);
      observations.add(observation);
      return (error, stage, reason) => observation.completions.add(_Completion(error, stage, reason));
    };
  });

  tearDown(() async {
    NativeRPCClient.onCall = null;
    await rpc.dispose();
    native.uninstall();
  });

  void expectEnd(Object? error, String stage, String? reason, {int index = 0}) {
    expect(observations.length, greaterThan(index));
    expect(observations[index].completions, hasLength(1));
    final completion = observations[index].completions.single;
    expect(completion.error, same(error));
    expect(completion.stage, stage);
    expect(completion.reason, reason);
  }

  void setTransport(FutureOr<String> Function(Map<String, Object?> request) send) {
    native.messenger.setMockDecodedMessageHandler<String>(native.channel, (data) async {
      final request = nativeRPCObject(jsonDecode(data!));
      if (request['control'] == 'reset') return 'ready';
      if (request['control'] == 'close') return 'closed';
      native.requests.add(request);
      return await send(request);
    });
  }

  test('begins before handshake and ends only after a null result settles', () async {
    native.respond = false;
    native.onReset = () {
      expect(observations, hasLength(1));
      expect(observations.single.method, 'sample.value');
      expect(observations.single.completions, isEmpty);
      return 'ready';
    };
    final call = rpc.call('sample.value');
    await pumpEventQueue();
    expect(observations, hasLength(1));
    expect(observations.single.completions, isEmpty);
    await native.send({'id': native.requests.single['id'], 'result': null});
    expect(await call, isNull);
    expectEnd(null, 'none', null);
  });

  test('observes invalid path before validation throws the original error', () async {
    final error = await _failure(rpc.call('invalid'));
    expect(error, isA<ArgumentError>());
    expectEnd(error, 'parse', 'invalid_params');
    expect(native.resets, 0);
  });

  test('observes a call on a disposed client', () async {
    await rpc.dispose();
    final error = await _failure(rpc.call('sample.closed'));
    expect(error, isA<NativeRPCError>().having((value) => value.code, 'code', -32004));
    expectEnd(error, 'lifecycle', 'connection_closed');
  });

  test('shared rejected handshake ends every call and the next call retries', () async {
    final gate = Completer<String>();
    native.onReset = () async => native.resets == 1 ? await gate.future : 'ready';
    final first = _failure(rpc.call('sample.first'));
    final second = _failure(rpc.call('sample.second'));
    await pumpEventQueue();
    expect(native.resets, 1);
    gate.complete('unavailable');
    final firstError = await first;
    final secondError = await second;
    expect(secondError, same(firstError));
    expectEnd(firstError, 'init', 'handshake_failed');
    expectEnd(secondError, 'init', 'handshake_failed', index: 1);
    native.result = (_) => 7;
    expect(await rpc.call('sample.retry'), 7);
    expect(native.resets, 2);
    expectEnd(null, 'none', null, index: 2);
  });

  test('preserves handshake exceptions and their original stack', () async {
    final error = StateError('reset failed');
    final stack = StackTrace.current;
    native.onReset = () => Error.throwWithStackTrace(error, stack);
    StackTrace? actualStack;
    Object? actualError;
    try {
      await rpc.call('sample.value');
    } catch (caught, caughtStack) {
      actualError = caught;
      actualStack = caughtStack;
    }
    expect(actualError, same(error));
    expect(actualStack.toString(), contains(stack.toString().split('\n').first));
    expectEnd(error, 'init', 'handshake_failed');
  });

  test('handshake timeout is distinct and late readiness cannot poison retry', () async {
    final gate = Completer<String>();
    addTearDown(() {
      if (!gate.isCompleted) gate.complete('ready');
    });
    native.onReset = () async => native.resets == 1 ? await gate.future : 'ready';
    final error = await _failure(rpc.call('sample.slow'));
    expect(error, isA<TimeoutException>());
    expectEnd(error, 'init', 'handshake_timeout');
    expect(await rpc.call('sample.retry'), isNull);
    gate.complete('ready');
    await pumpEventQueue();
    expect(await rpc.call('sample.next'), isNull);
    expect(native.resets, 2);
    expectEnd(null, 'none', null, index: 1);
    expectEnd(null, 'none', null, index: 2);
  });

  test('close during handshake preserves lifecycle failure after readiness', () async {
    final gate = Completer<String>();
    native.onReset = () => gate.future;
    final failure = _failure(rpc.call('sample.pending'));
    await pumpEventQueue();
    final dispose = rpc.dispose();
    gate.complete('ready');
    final error = await failure;
    await dispose;
    expectEnd(error, 'lifecycle', 'connection_closed');
    expect(native.requests, isEmpty);
  });

  test('request encoding failure preserves the error without sending a request', () async {
    final error = await _failure(rpc.call('sample.encode', {'value': Object()}));
    expect(error, isA<JsonUnsupportedObjectError>());
    expectEnd(error, 'parse', 'request_encode_failed');
    expect(native.requests, isEmpty);
  });

  test('send exceptions preserve the error and stack', () async {
    final error = StateError('send failed');
    final stack = StackTrace.current;
    setTransport((_) => Error.throwWithStackTrace(error, stack));
    Object? actualError;
    StackTrace? actualStack;
    try {
      await rpc.call('sample.send');
    } catch (caught, caughtStack) {
      actualError = caught;
      actualStack = caughtStack;
    }
    expect(actualError, same(error));
    expect(actualStack.toString(), contains(stack.toString().split('\n').first));
    expectEnd(error, 'transport', 'send_failed');
  });

  test('transport rejection has its own origin', () async {
    setTransport((_) => 'rejected');
    Object? error;
    StackTrace? stack;
    try {
      await rpc.call('sample.send');
    } catch (caught, caughtStack) {
      error = caught;
      stack = caughtStack;
    }
    expect(error, isA<NativeRPCError>().having((value) => value.code, 'code', -32004));
    expect(stack.toString().split('\n').first, contains('NativeRPCClient.call'));
    expectEnd(error, 'transport', 'transport_rejected');
  });

  test('local execution timeout ignores late response and late send rejection', () async {
    final acknowledgement = Completer<String>();
    setTransport((_) => acknowledgement.future);
    final error = await _failure(rpc.call('sample.slow'));
    expect(error, isA<NativeRPCError>().having((value) => value.code, 'code', -32003));
    expectEnd(error, 'execute', 'execution_timeout');
    await native.send({'id': native.requests.single['id'], 'result': 99});
    acknowledgement.complete('rejected');
    await pumpEventQueue();
    expectEnd(error, 'execute', 'execution_timeout');
  });

  test('native minus 32003 remains an RPC error and preserves its payload', () async {
    native.respond = false;
    final failure = _failure(rpc.call('sample.missing'));
    await pumpEventQueue();
    await native.send({
      'id': native.requests.single['id'],
      'error': {
        'code': -32003,
        'message': 'EVENT_NOT_DECLARED',
        'data': {'native': true},
      },
    });
    final error = await failure;
    expect(error, isA<NativeRPCError>().having((value) => value.data, 'data', {'native': true}));
    expectEnd(error, 'execute', 'rpc_error');
  });

  test('missing response contract is an invalid response', () async {
    native.respond = false;
    final failure = _failure(rpc.call('sample.invalid'));
    await pumpEventQueue();
    await native.send({'id': native.requests.single['id']});
    final error = await failure;
    expect(error, isA<NativeRPCError>().having((value) => value.code, 'code', -32600));
    expectEnd(error, 'parse', 'invalid_response');
  });

  test('malformed response fails all pending calls once with the same error', () async {
    native.respond = false;
    final first = _failure(rpc.call('sample.first'));
    final second = _failure(rpc.call('sample.second'));
    await pumpEventQueue();
    await native.send({
      'id': native.requests.first['id'],
      'error': {'code': 'wrong'}
    });
    final error = await first;
    expect(await second, same(error));
    expect(error, isA<NativeRPCError>().having((value) => value.code, 'code', -32700));
    expectEnd(error, 'parse', 'invalid_response');
    expectEnd(error, 'parse', 'invalid_response', index: 1);
  });

  test('native detach ends pending calls and later calls as lifecycle failures', () async {
    native.respond = false;
    final failure = _failure(rpc.call('sample.pending'));
    await pumpEventQueue();
    await native.send({'control': 'closed'});
    final error = await failure;
    expectEnd(error, 'lifecycle', 'connection_closed');
    final laterError = await _failure(rpc.call('sample.closed'));
    expectEnd(laterError, 'lifecycle', 'connection_closed', index: 1);
  });

  test('dispose ends every pending call once and ignores old responses', () async {
    native.respond = false;
    final failure = _failure(rpc.call('sample.pending'));
    await pumpEventQueue();
    final id = native.requests.single['id'];
    await rpc.dispose();
    final error = await failure;
    await native.send({'id': id, 'result': 99});
    expectEnd(error, 'lifecycle', 'connection_closed');
  });

  test('settled success wins over duplicate responses and late send failure', () async {
    final acknowledgement = Completer<String>();
    setTransport((_) => acknowledgement.future);
    final call = rpc.call('sample.value');
    await pumpEventQueue();
    final id = native.requests.single['id'];
    await native.send({'id': id, 'result': 42});
    expect(await call, 42);
    await native.send({
      'id': id,
      'error': {'code': -32601, 'message': 'duplicate'}
    });
    acknowledgement.completeError(StateError('late transport failure'));
    await pumpEventQueue();
    expectEnd(null, 'none', null);
  });

  test('settled native error keeps its origin after duplicate and late acknowledgement', () async {
    final acknowledgement = Completer<String>();
    setTransport((_) => acknowledgement.future);
    final failure = _failure(rpc.call('sample.value'));
    await pumpEventQueue();
    final id = native.requests.single['id'];
    await native.send({
      'id': id,
      'error': {'code': -32003, 'message': 'native failure'}
    });
    final error = await failure;
    await native.send({'id': id, 'result': 42});
    acknowledgement.complete('rejected');
    await pumpEventQueue();
    expectEnd(error, 'execute', 'rpc_error');
  });

  test('in-flight completion retains the observer installed at begin', () async {
    native.respond = false;
    final first = rpc.call('sample.first');
    await pumpEventQueue();
    final replacement = <String>[];
    NativeRPCClient.onCall = (method, _) {
      replacement.add('begin:$method');
      return (_, __, ___) => replacement.add('end:$method');
    };
    await native.send({'id': native.requests.single['id'], 'result': 1});
    expect(await first, 1);
    expectEnd(null, 'none', null);
    native.respond = true;
    expect(await rpc.call('sample.second'), isNull);
    expect(replacement, ['begin:sample.second', 'end:sample.second']);
  });

  test('throwing begin and completion callbacks cannot alter success or failure', () async {
    NativeRPCClient.onCall = (_, __) => throw StateError('begin failed');
    native.result = (_) => 11;
    expect(await rpc.call('sample.first'), 11);
    await expectLater(rpc.call('invalid'), throwsA(isA<ArgumentError>()));
    var completions = 0;
    NativeRPCClient.onCall = (_, __) => (_, __, ___) {
          completions++;
          throw StateError('end failed');
        };
    expect(await rpc.call('sample.second'), 11);
    await expectLater(rpc.call('invalid'), throwsA(isA<ArgumentError>()));
    expect(completions, 2);
  });

  test('a null observer completion has no effect', () async {
    var begins = 0;
    NativeRPCClient.onCall = (_, __) {
      begins++;
      return null;
    };
    expect(await rpc.call('sample.first'), isNull);
    expect(begins, 1);
  });

  test('separate client lifecycles each observe calls despite reused request ids', () async {
    expect(await rpc.call('sample.first'), isNull);
    await rpc.dispose();
    rpc = NativeRPCClient(timeout: const Duration(milliseconds: 100));
    expect(await rpc.call('sample.second'), isNull);
    expect(native.requests.map((request) => request['id']), ['0', '0']);
    expect(observations.map((observation) => observation.method), ['sample.first', 'sample.second']);
    expectEnd(null, 'none', null);
    expectEnd(null, 'none', null, index: 1);
    expect(native.resets, 2);
  });

  test('listeners and pushes observe only actual subscribe and unsubscribe calls', () async {
    final values = <Object?>[];
    final stream = rpc.events('sample.changed');
    expect(observations, isEmpty);
    final first = stream.listen(values.add);
    final second = stream.listen(values.add);
    await pumpEventQueue();
    expect(observations, hasLength(1));
    expect(observations.single.method, 'rpc.subscribe');
    expect(observations.single.eventPath, 'sample.changed');
    await native.send({'method': 'sample.changed', 'params': 'private event payload'});
    await pumpEventQueue();
    expect(values, ['private event payload', 'private event payload']);
    expect(observations, hasLength(1));
    await first.cancel();
    expect(observations, hasLength(1));
    await second.cancel();
    await pumpEventQueue();
    expect(observations.map((observation) => observation.method), ['rpc.subscribe', 'rpc.unsubscribe']);
    expect(observations.last.eventPath, 'sample.changed');
    expectEnd(null, 'none', null);
    expectEnd(null, 'none', null, index: 1);
  });

  test('ordinary calls do not expose an event parameter to the observer', () async {
    expect(await rpc.call('sample.method', {'event': 'private event value', 'secret': 'private'}), isNull);
    expect(observations, hasLength(1));
    expect(observations.single.method, 'sample.method');
    expect(observations.single.eventPath, isNull);
    expectEnd(null, 'none', null);
  });
}
