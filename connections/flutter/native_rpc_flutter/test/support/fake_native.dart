import 'dart:async';
import 'dart:convert';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:native_rpc_flutter/native_rpc_flutter.dart';

/// Simulates the native side across the real StringCodec boundary.
final class FakeNative {
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  final channel = const BasicMessageChannel<String>(NativeRPCClient.channelName, StringCodec());
  final requests = <Map<String, Object?>>[];
  FutureOr<Object?> Function(Map<String, Object?>)? result;
  FutureOr<void> Function(Map<String, Object?>)? beforeResult;
  bool respond = true;
  int resets = 0;
  int closes = 0;
  FutureOr<String> Function()? onReset;
  final subscriptions = <String, int>{};

  void install() {
    messenger.setMockDecodedMessageHandler<String>(channel, (data) async {
      final request = nativeRPCObject(jsonDecode(data!));
      if (request['control'] == 'reset') {
        resets++;
        subscriptions.clear();
        return await onReset?.call() ?? 'ready';
      }
      if (request['control'] == 'close') {
        closes++;
        subscriptions.clear();
        return 'closed';
      }
      requests.add(request);
      final params = request['params'];
      if (params is Map && params['event'] is String) {
        final event = params['event'] as String;
        if (request['method'] == 'rpc.subscribe') subscriptions[event] = (subscriptions[event] ?? 0) + 1;
        if (request['method'] == 'rpc.unsubscribe') {
          final count = subscriptions[event] ?? 0;
          subscriptions[event] = count > 0 ? count - 1 : 0;
        }
      }
      if (respond) {
        await beforeResult?.call(request);
        final value = await result?.call(request);
        await send({'id': request['id'], 'result': value});
      }
      return 'accepted';
    });
  }

  Future<void> send(Map<String, Object?> message) async {
    await messenger.handlePlatformMessage(NativeRPCClient.channelName, const StringCodec().encodeMessage(jsonEncode(message)), (_) {});
  }

  void uninstall() => messenger.setMockDecodedMessageHandler<String>(channel, null);
}
