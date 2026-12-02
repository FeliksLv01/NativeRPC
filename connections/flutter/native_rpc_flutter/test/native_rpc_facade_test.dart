import 'package:flutter_test/flutter_test.dart';
import 'package:native_rpc_flutter/native_rpc_flutter.dart';

import 'support/fake_native.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late FakeNative native;

  setUp(() {
    native = FakeNative()..install();
  });

  tearDown(() async {
    await NativeRPC.dispose();
    native.uninstall();
  });

  test('NativeRPC facade delegates calls, events, and cleanup to shared client', () async {
    native.result = (req) => req['method'] == 'counter.increment' ? 1 : null;

    expect(await NativeRPC.call<int>('counter.increment'), 1);

    final events = <Object?>[];
    void handler(Object? data) => events.add(data);

    NativeRPC.on('counter.countChanged', handler);
    await pumpEventQueue();
    await native.send({
      'method': 'counter.countChanged',
      'params': {'count': 1}
    });
    await pumpEventQueue();
    expect(events, [
      {'count': 1}
    ]);

    await NativeRPC.off('counter.countChanged', handler);
    await pumpEventQueue();
    expect(native.subscriptions['counter.countChanged'], 0);

    await NativeRPC.dispose();
    expect(native.closes, 1);
  });
}
