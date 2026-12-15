import 'dart:async';

import 'client.dart';

/// Callback type for dynamic event listeners registered via [NativeRPC.on].
typedef NativeRPCEventHandler = void Function(Object? data);

/// Convenience static facade over [NativeRPCClient.shared] for dynamic RPC calls.
///
/// Generated typed clients call [NativeRPCClient.shared] directly.
abstract final class NativeRPC {
  static final Map<String, Map<NativeRPCEventHandler, StreamSubscription<Object?>>>
      _subscriptions = {};

  /// Calls a native RPC method (`"service.method"`) and casts the result to [T].
  /// Pass a map for a named parameter object or a list for positional arguments.
  static Future<T> call<T>(String method, [Object? params]) async {
    final result = await NativeRPCClient.shared.call(method, params);
    return result as T;
  }

  /// Returns the broadcast stream for a native event (`"service.event"`).
  static Stream<Object?> events(String event) => NativeRPCClient.shared.events(event);

  /// Alias of [events] for stream-based listeners.
  static Stream<Object?> stream(String event) => events(event);

  /// Subscribes a callback handler to [event]. Remove with [off].
  static void on(String event, NativeRPCEventHandler handler) {
    final listeners = _subscriptions.putIfAbsent(event, () => {});
    if (listeners.containsKey(handler)) return;
    listeners[handler] = events(event).listen(handler);
  }

  /// Removes a callback handler previously registered with [on].
  static Future<void> off(String event, NativeRPCEventHandler handler) async {
    final listeners = _subscriptions[event];
    if (listeners == null) return;
    final sub = listeners.remove(handler);
    if (listeners.isEmpty) {
      _subscriptions.remove(event);
    }
    await sub?.cancel();
  }

  /// Cancels dynamic event subscriptions and disposes [NativeRPCClient.shared].
  static Future<void> dispose() async {
    final subs = _subscriptions.values.expand((m) => m.values).toList();
    _subscriptions.clear();
    for (final sub in subs) {
      await sub.cancel();
    }
    await NativeRPCClient.shared.dispose();
  }
}
