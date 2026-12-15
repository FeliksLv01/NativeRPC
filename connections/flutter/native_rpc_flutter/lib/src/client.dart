import 'dart:async';
import 'dart:convert';
import 'dart:ffi';
import 'dart:io' show Platform;

import 'package:flutter/services.dart';

part 'ffi_client.dart';

/// Protocol error returned by NativeRPC calls, preserving native error code and optional data.
final class NativeRPCError implements Exception {
  const NativeRPCError(this.code, this.message, [this.data]);

  final int code;
  final String message;
  final Object? data;

  @override
  String toString() => 'NativeRPCError($code, $message)';
}

/// Completion callback for observing a single raw RPC call.
///
/// The [error] object is identical to the error delivered to the caller (or `null` on success).
typedef NativeRPCCallCompletion = void Function(
  Object? error,
  String failureStage,
  String? reasonCode,
);

/// Per-engine NativeRPC transport client over `BasicMessageChannel<String?>`.
///
/// Call [dispose] when shutting down a dedicated client instance to cancel
/// pending requests, close event streams, and tear down native services.
final class NativeRPCClient {
  NativeRPCClient({
    BinaryMessenger? messenger,
    this.timeout = const Duration(seconds: 30),
  }) : _channel = BasicMessageChannel<String?>(
          channelName,
          const StringCodec(),
          binaryMessenger: messenger,
        ) {
    _channel.setMessageHandler(_receive);
  }

  /// Dedicated BasicMessageChannel name shared between Dart, iOS, and Android.
  static const channelName = 'native_rpc';

  /// Optional per-isolate call observer; returned completion belongs to that single call.
  static NativeRPCCallCompletion? Function(String method, String? eventPath)? onCall;

  static NativeRPCClient? _shared;

  /// Shared transport client for the current isolate (used by generated typed services).
  static NativeRPCClient get shared => _shared ??= NativeRPCClient();

  static final Object _userInteractionKey = Object();

  /// Runs an interactive RPC call (such as a picker or permission prompt) without
  /// an execution timeout while keeping handshake and transport acceptance timeouts.
  static Future<T> waitForUser<T>(Future<T> Function() invoke) => runZoned(invoke, zoneValues: {_userInteractionKey: true});

  final Duration timeout;
  final BasicMessageChannel<String?> _channel;
  final Map<String, _PendingCall> _pending = {};
  final Map<String, _EventState> _events = {};
  Future<void>? _ready;
  int _sequence = 0;
  bool _closed = false;
  bool _initializationAttempted = false;

  Future<void> _initialize() async {
    final attempt = _ready ??= _handshake();
    try {
      await attempt;
    } catch (_) {
      if (identical(_ready, attempt)) _ready = null;
      rethrow;
    }
  }

  Future<void> _handshake() async {
    _initializationAttempted = true;
    // Only generated/shared bindings use FFI. Dedicated messengers stay isolated.
    final ffi = identical(_shared, this) ? NativeRPCFFIClient.shared : null;
    final reply = await _channel.send(jsonEncode({
      'control': 'reset',
      if (ffi != null) 'ffiScope': ffi._scopeId(),
    })).timeout(timeout);
    if (reply != 'ready') {
      throw const NativeRPCError(-32004, 'NativeRPC plugin is unavailable');
    }
  }

  /// Sends a raw protocol request (`"service.method"`).
  /// Pass a map for a named parameter object or a list for positional arguments.
  Future<Object?> call(String method, [Object? params]) async {
    final waitsForUser = Zone.current[_userInteractionKey] == true;
    NativeRPCCallCompletion? completion;
    try {
      final observer = onCall;
      if (observer != null) {
        final eventPath = params is Map && (method == 'rpc.subscribe' || method == 'rpc.unsubscribe') ? params['event'] : null;
        completion = observer(method, eventPath is String ? eventPath : null);
      }
    } catch (_) {
      // Observer errors must never alter the RPC call outcome.
    }

    final pending = _PendingCall();
    Object? failure;
    var failureStage = 'parse';
    var reasonCode = 'invalid_params';
    try {
      _validatePath(method);
      if (params != null && params is! Map && params is! List) {
        throw const NativeRPCError(-32602, 'Expected a parameter object or positional argument list');
      }
      failureStage = 'lifecycle';
      reasonCode = 'connection_closed';
      if (_closed) {
        throw const NativeRPCError(-32004, 'NativeRPC client is closed');
      }
      try {
        await _initialize();
      } catch (error) {
        pending.recordFailure(
          'init',
          error is TimeoutException ? 'handshake_timeout' : 'handshake_failed',
        );
        rethrow;
      }
      if (_closed) {
        throw const NativeRPCError(-32004, 'NativeRPC client is closed');
      }

      final id = '${_sequence++}';
      _pending[id] = pending;

      // Attach timeout before sending so synchronous replies or send failures
      // cannot become unhandled async errors.
      final result = waitsForUser
          ? pending.completer.future
          : pending.completer.future.timeout(timeout, onTimeout: () {
              pending.recordFailure('execute', 'execution_timeout');
              throw NativeRPCError(-32003, 'NativeRPC timed out: $method');
            });

      unawaited(() async {
        final String request;
        try {
          request = jsonEncode({
            'id': id,
            'method': method,
            if (params != null) 'params': params,
          });
        } catch (error, stack) {
          _pending.remove(id)?.fail(error, 'parse', 'request_encode_failed', stack);
          return;
        }
        try {
          final delivery = _channel.send(request);
          final reply = await (waitsForUser ? delivery.timeout(timeout) : delivery);
          if (reply != 'accepted') {
            _pending[id]?.recordFailure('transport', 'transport_rejected');
            throw const NativeRPCError(-32004, 'NativeRPC transport rejected request');
          }
        } catch (error, stack) {
          _pending.remove(id)?.fail(error, 'transport', 'send_failed', stack);
        }
      }());

      try {
        return await result;
      } finally {
        _pending.remove(id);
      }
    } catch (error) {
      failure = error;
      pending.recordFailure(failureStage, reasonCode);
      rethrow;
    } finally {
      try {
        completion?.call(failure, pending.failureStage, pending.reasonCode);
      } catch (_) {
        // Observer errors must never alter the RPC call outcome.
      }
    }
  }

  /// Broadcast stream for a native event (`"service.event"`).
  ///
  /// Automatically sends `rpc.subscribe` on first listener and `rpc.unsubscribe`
  /// when the last listener cancels, serializing subscribe/unsubscribe transitions.
  Stream<Object?> events(String path) {
    _validatePath(path);
    if (_closed) {
      throw const NativeRPCError(-32004, 'NativeRPC client is closed');
    }
    return _events.putIfAbsent(path, () => _EventState(this, path)).controller.stream;
  }

  Future<String?> _receive(String? data) async {
    if (_closed || data == null) return null;
    try {
      final message = nativeRPCObject(jsonDecode(data));
      if (message['control'] == 'closed') {
        await _closeLocal();
        if (identical(_shared, this)) _shared = null;
      } else if (message['id'] is String) {
        final pending = _pending[message['id']];
        if (pending == null) return null; // Late reply after timeout or previous session.
        if (message['error'] != null) {
          final error = nativeRPCObject(message['error']);
          final failure = NativeRPCError(
            error['code'] as int,
            error['message'] as String,
            error['data'],
          );
          _pending.remove(message['id']);
          pending.fail(failure, 'execute', 'rpc_error');
        } else if (message.containsKey('result')) {
          _pending.remove(message['id']);
          pending.completer.complete(message['result']);
        } else {
          _pending.remove(message['id']);
          pending.fail(
            const NativeRPCError(-32600, 'RPC response has no result or error'),
            'parse',
            'invalid_response',
          );
        }
      } else if (message['method'] is String) {
        final event = _events[message['method']];
        if (event != null && !event.controller.isClosed) {
          event.controller.add(message['params']);
        }
      }
    } catch (error, stack) {
      _failPending(
        NativeRPCError(-32700, 'Malformed NativeRPC response', error.toString()),
        'parse',
        'invalid_response',
        stack,
      );
    }
    return null;
  }

  void _failPending(Object error, String stage, String reason, [StackTrace? stack]) {
    final pending = _pending.values.toList();
    _pending.clear();
    for (final call in pending) {
      call.fail(error, stage, reason, stack);
    }
  }

  Future<void> _closeLocal() async {
    if (_closed) return;
    _closed = true;
    _channel.setMessageHandler(null);
    if (identical(_shared, this)) NativeRPCFFIClient._shared?.dispose();
    _failPending(
      const NativeRPCError(-32004, 'NativeRPC connection closed'),
      'lifecycle',
      'connection_closed',
    );
    for (final event in _events.values) {
      // Do not block teardown on paused stream listeners.
      unawaited(event.controller.close());
    }
    _events.clear();
  }

  /// Closes the client, fails pending requests, closes event streams, and notifies native.
  Future<void> dispose() async {
    if (_closed) return;
    final initialized = _ready;
    await _closeLocal();
    if (_initializationAttempted) {
      try {
        await initialized;
      } catch (_) {
        // Native may have created a connection even if handshake failed; still send close.
      }
      try {
        await _channel.send(jsonEncode({'control': 'close'})).timeout(timeout);
      } catch (_) {
        // Local resources are released; engine detach will still clean up native state.
      }
    }
    if (identical(_shared, this)) _shared = null;
  }

  static void _validatePath(String path) {
    final separator = path.lastIndexOf('.');
    if (separator <= 0 || separator == path.length - 1) {
      throw ArgumentError.value(path, 'path', 'Expected service.member');
    }
  }
}

final class _PendingCall {
  final completer = Completer<Object?>();
  String failureStage = 'none';
  String? reasonCode;

  void recordFailure(String stage, String reason) {
    if (reasonCode != null) return;
    failureStage = stage;
    reasonCode = reason;
  }

  void fail(Object error, String stage, String reason, [StackTrace? stack]) {
    if (completer.isCompleted) return;
    recordFailure(stage, reason);
    completer.completeError(error, stack);
  }
}

final class _EventState {
  _EventState(this.client, this.path) {
    controller = StreamController<Object?>.broadcast(
      onListen: () {
        wanted = true;
        unawaited(sync());
      },
      onCancel: () {
        wanted = false;
        unawaited(sync());
      },
    );
  }

  final NativeRPCClient client;
  final String path;
  late final StreamController<Object?> controller;
  bool wanted = false;
  bool subscribed = false;
  Future<void> tail = Future.value();

  Future<void> sync() => tail = tail.then((_) async {
        while (!client._closed && wanted != subscribed) {
          final target = wanted;
          try {
            await client.call(target ? 'rpc.subscribe' : 'rpc.unsubscribe', {'event': path});
            subscribed = target;
          } catch (error, stack) {
            if (!controller.isClosed) controller.addError(error, stack);
            // Fail closed when subscription state is uncertain so native producers are released.
            await client.dispose();
            break;
          }
        }
      });
}

/// Strict JSON object decoder shared by generated Dart contracts.
Map<String, Object?> nativeRPCObject(Object? value) {
  if (value is! Map || value.keys.any((key) => key is! String)) {
    throw const NativeRPCError(-32700, 'Expected JSON object');
  }
  return Map<String, Object?>.from(value);
}

/// Strict JSON scalar/collection decoder shared by generated Dart contracts.
T nativeRPCValue<T>(Object? value) {
  if (value is! T) {
    throw NativeRPCError(-32700, 'Expected $T, received ${value.runtimeType}');
  }
  return value;
}
