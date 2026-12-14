part of 'client.dart';

typedef _OpenNative = Pointer<Uint8> Function(Pointer<Uint8> syncServicesCsv);
typedef _OpenDart = Pointer<Uint8> Function(Pointer<Uint8> syncServicesCsv);

typedef _CallBinarySyncNative = Pointer<Uint8> Function(
  Pointer<Uint8> scope,
  Pointer<Uint8> service,
  Pointer<Uint8> method,
  Pointer<Uint8> inPtr,
  Int32 inLen,
  Pointer<Int32> outLen,
  Pointer<Int32> outStatus,
);
typedef _CallBinarySyncDart = Pointer<Uint8> Function(
  Pointer<Uint8> scope,
  Pointer<Uint8> service,
  Pointer<Uint8> method,
  Pointer<Uint8> inPtr,
  int inLen,
  Pointer<Int32> outLen,
  Pointer<Int32> outStatus,
);

typedef _AsyncCallbackNative = Void Function(
  Int64 requestId,
  Int32 status,
  Pointer<Uint8> dataPtr,
  Int32 dataLen,
);

typedef _CallBinaryAsyncNative = Void Function(
  Pointer<Uint8> scope,
  Pointer<Uint8> service,
  Pointer<Uint8> method,
  Pointer<Uint8> inPtr,
  Int32 inLen,
  Int64 requestId,
  Pointer<NativeFunction<_AsyncCallbackNative>> callback,
);
typedef _CallBinaryAsyncDart = void Function(
  Pointer<Uint8> scope,
  Pointer<Uint8> service,
  Pointer<Uint8> method,
  Pointer<Uint8> inPtr,
  int inLen,
  int requestId,
  Pointer<NativeFunction<_AsyncCallbackNative>> callback,
);

typedef _CloseNative = Void Function(Pointer<Uint8> scope);
typedef _CloseDart = void Function(Pointer<Uint8> scope);

typedef _FreeNative = Void Function(Pointer<Uint8> ptr);
typedef _FreeDart = void Function(Pointer<Uint8> ptr);

typedef _MallocNative = Pointer<Uint8> Function(IntPtr size);
typedef _MallocDart = Pointer<Uint8> Function(int size);

/// High-performance `dart:ffi` transport client for NativeRPC.
///
/// Communicates with `NativeRPCFFIRuntime` over a fixed set of C ABI symbols,
/// routing all calls through `NativeRPCStub` and `NativeRPCInterceptor` while
/// avoiding Platform Channel thread hops and JSON serialization.
final class NativeRPCFFIClient {
  NativeRPCFFIClient._(DynamicLibrary lib)
      : _open = lib.lookupFunction<_OpenNative, _OpenDart>('nrpc_ffi_open'),
        _callSync = lib.lookupFunction<_CallBinarySyncNative, _CallBinarySyncDart>('nrpc_ffi_call_binary_sync'),
        _callAsync = lib.lookupFunction<_CallBinaryAsyncNative, _CallBinaryAsyncDart>('nrpc_ffi_call_binary_async'),
        _close = lib.lookupFunction<_CloseNative, _CloseDart>('nrpc_ffi_close'),
        _free = lib.lookupFunction<_FreeNative, _FreeDart>('nrpc_ffi_free'),
        _freeCStr = lib.lookupFunction<_FreeNative, _FreeDart>('nrpc_ffi_free_cstr'),
        _malloc = DynamicLibrary.process().lookupFunction<_MallocNative, _MallocDart>('malloc'),
        _cFree = DynamicLibrary.process().lookupFunction<_FreeNative, _FreeDart>('free') {
    _asyncCallable = NativeCallable<_AsyncCallbackNative>.listener(_onAsyncComplete);
  }

  /// Creates an FFI client bound to [library].
  /// Returns `null` if the native FFI symbols are unavailable on the current platform.
  static NativeRPCFFIClient? tryCreate([DynamicLibrary? library]) {
    try {
      final lib = library ?? (Platform.isAndroid ? DynamicLibrary.open('libnative_rpc_ffi.so') : DynamicLibrary.process());
      if (!lib.providesSymbol('nrpc_ffi_open') ||
          !lib.providesSymbol('nrpc_ffi_call_binary_sync') ||
          !lib.providesSymbol('nrpc_ffi_call_binary_async')) {
        return null;
      }
      return NativeRPCFFIClient._(lib);
    } catch (_) {
      return null;
    }
  }

  static NativeRPCFFIClient? _shared;
  static bool _sharedChecked = false;

  /// Shared FFI transport client if available on the current platform, otherwise `null`.
  static NativeRPCFFIClient? get shared {
    if (!_sharedChecked) {
      _sharedChecked = true;
      _shared = tryCreate();
    }
    return _shared;
  }

  /// Whether the native FFI transport is available in the current process.
  static bool get isAvailable => shared != null;

  final _OpenDart _open;
  final _CallBinarySyncDart _callSync;
  final _CallBinaryAsyncDart _callAsync;
  final _CloseDart _close;
  final _FreeDart _free;
  final _FreeDart _freeCStr;
  final _MallocDart _malloc;
  final _FreeDart _cFree;

  late final NativeCallable<_AsyncCallbackNative> _asyncCallable;
  final Map<int, Completer<Uint8List>> _pendingAsync = {};
  int _nextRequestId = 1;
  Pointer<Uint8> _scope = nullptr;
  bool _disposed = false;

  bool get isOpen => _scope != nullptr && !_disposed;

  /// Opens a native `NativeRPCStub` session and optionally pre-warms [syncServices]
  /// so subsequent [callBinarySync] calls execute without MainActor hops.
  void open({List<String> syncServices = const []}) {
    if (_disposed) {
      throw const NativeRPCError(-32004, 'NativeRPCFFIClient is disposed');
    }
    if (_scope != nullptr) return;
    final csvPtr = _allocCString(syncServices.join(','));
    try {
      final scope = _open(csvPtr);
      if (scope == nullptr) {
        throw const NativeRPCError(-32004, 'Failed to open NativeRPC FFI session');
      }
      _scope = scope;
    } finally {
      _cFree(csvPtr);
    }
  }

  String _scopeId() {
    open();
    var length = 0;
    while (_scope[length] != 0) {
      length++;
    }
    return utf8.decode(_scope.asTypedList(length));
  }

  /// Warm services run directly on the caller. First use of another service may hop to native main.
  Uint8List callBinarySync(String service, String method, [Uint8List? payload]) {
    if (_disposed) {
      throw const NativeRPCError(-32004, 'NativeRPCFFIClient is disposed');
    }
    if (_scope == nullptr) {
      open(syncServices: [service]);
    }
    if (identical(_shared, this) && NativeRPCClient._shared?._ready == null) {
      // A sync-only session also needs an engine owner for detach and hot restart.
      // Sync dispatch cannot await the handshake. An async caller retries if it fails.
      NativeRPCClient.shared._initialize().ignore();
    }

    final svcPtr = _allocCString(service);
    final methodPtr = _allocCString(method);
    final outLen = _malloc(4).cast<Int32>();
    final outStatus = _malloc(4).cast<Int32>();
    final input = payload ?? Uint8List(0);
    final inPtr = input.isEmpty ? nullptr : _malloc(input.length);

    try {
      if (input.isNotEmpty) {
        inPtr.asTypedList(input.length).setAll(0, input);
      }
      final resPtr = _callSync(_scope, svcPtr, methodPtr, inPtr, input.length, outLen, outStatus);
      final status = outStatus.value;
      final len = outLen.value;
      final bytes = (resPtr != nullptr && len > 0)
          ? Uint8List.fromList(resPtr.asTypedList(len))
          : Uint8List(0);
      if (resPtr != nullptr) _free(resPtr);

      if (status != 0) {
        throw NativeRPCError(status, utf8.decode(bytes, allowMalformed: true));
      }
      return bytes;
    } finally {
      _cFree(svcPtr);
      _cFree(methodPtr);
      _cFree(outLen.cast());
      _cFree(outStatus.cast());
      if (inPtr != nullptr) _cFree(inPtr);
    }
  }

  /// Executes an asynchronous binary RPC call through `NativeRPCStub`.
  /// Supports `AsyncFunction`, `BackgroundAsyncFunction`, and lazy service creation.
  Future<Uint8List> callBinaryAsync(String service, String method, [Uint8List? payload]) async {
    if (identical(_shared, this)) {
      // Attach host context and the event sink before any asynchronous service can emit.
      await NativeRPCClient.shared._initialize();
    }
    if (_disposed) {
      return Future<Uint8List>.error(const NativeRPCError(-32004, 'NativeRPCFFIClient is disposed'));
    }
    if (_scope == nullptr) {
      open();
    }

    final requestId = _nextRequestId++;
    final completer = Completer<Uint8List>();
    _pendingAsync[requestId] = completer;

    final svcPtr = _allocCString(service);
    final methodPtr = _allocCString(method);
    final input = payload ?? Uint8List(0);
    final inPtr = input.isEmpty ? nullptr : _malloc(input.length);

    try {
      if (input.isNotEmpty) {
        inPtr.asTypedList(input.length).setAll(0, input);
      }
      _callAsync(
        _scope,
        svcPtr,
        methodPtr,
        inPtr,
        input.length,
        requestId,
        _asyncCallable.nativeFunction,
      );
    } catch (error, stackTrace) {
      _pendingAsync.remove(requestId);
      completer.completeError(error, stackTrace);
    } finally {
      _cFree(svcPtr);
      _cFree(methodPtr);
      if (inPtr != nullptr) _cFree(inPtr);
    }

    return completer.future;
  }

  void _onAsyncComplete(int requestId, int status, Pointer<Uint8> dataPtr, int dataLen) {
    final bytes = (dataPtr != nullptr && dataLen > 0)
        ? Uint8List.fromList(dataPtr.asTypedList(dataLen))
        : Uint8List(0);
    if (dataPtr != nullptr) _free(dataPtr);

    final completer = _pendingAsync.remove(requestId);
    if (_disposed && _pendingAsync.isEmpty) _asyncCallable.close();
    if (completer == null || completer.isCompleted) return;

    if (status != 0) {
      completer.completeError(NativeRPCError(status, utf8.decode(bytes, allowMalformed: true)));
    } else {
      completer.complete(bytes);
    }
  }

  /// Closes the native session, destroys owned services, and releases FFI resources.
  void dispose() {
    if (_disposed) return;
    _disposed = true;
    if (identical(_shared, this)) {
      _shared = null;
      _sharedChecked = false;
      final channel = NativeRPCClient._shared;
      if (channel != null && !channel._closed) {
        NativeRPCClient._shared = null;
        unawaited(channel._closeLocal());
      }
    }
    if (_scope != nullptr) {
      _close(_scope);
      _freeCStr(_scope);
      _scope = nullptr;
    }
    for (final completer in _pendingAsync.values) {
      if (!completer.isCompleted) {
        completer.completeError(const NativeRPCError(-32004, 'NativeRPCFFIClient is disposed'));
      }
    }
    if (_pendingAsync.isEmpty) _asyncCallable.close();
  }

  Pointer<Uint8> _allocCString(String s) {
    final bytes = utf8.encode(s);
    final ptr = _malloc(bytes.length + 1);
    ptr.asTypedList(bytes.length).setAll(0, bytes);
    ptr[bytes.length] = 0;
    return ptr;
  }
}
