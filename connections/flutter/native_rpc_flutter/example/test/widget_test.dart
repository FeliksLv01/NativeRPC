import 'dart:convert';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:native_rpc_example/main.dart';
import 'package:native_rpc_flutter/native_rpc_flutter.dart';

void main() {
  testWidgets('CounterPage connects via NativeRPC and increments counter', (WidgetTester tester) async {
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    const channel = BasicMessageChannel<String>(NativeRPCClient.channelName, StringCodec());
    var count = 0;

    messenger.setMockDecodedMessageHandler<String>(channel, (data) async {
      final msg = jsonDecode(data!) as Map<String, dynamic>;
      if (msg['control'] == 'reset') return 'ready';
      if (msg['control'] == 'close') return 'closed';
      final id = msg['id'];
      final method = msg['method'];
      Object? result;
      if (method == 'counter.getValue') result = count;
      if (method == 'counter.increment') result = ++count;
      if (method == 'rpc.subscribe' || method == 'rpc.unsubscribe') result = true;
      await messenger.handlePlatformMessage(
        NativeRPCClient.channelName,
        const StringCodec().encodeMessage(jsonEncode({'id': id, 'result': result})),
        (_) {},
      );
      return 'accepted';
    });

    addTearDown(() async {
      await NativeRPC.dispose();
      messenger.setMockDecodedMessageHandler<String>(channel, null);
    });

    await tester.pumpWidget(const MyApp());
    await tester.pumpAndSettle();

    expect(find.text('NativeRPC Counter'), findsOneWidget);
    expect(find.text('Status: Connected'), findsOneWidget);
    expect(find.text('0'), findsOneWidget);

    await tester.tap(find.text('Increment'));
    await tester.pumpAndSettle();
    expect(find.text('1'), findsOneWidget);
  });
}
