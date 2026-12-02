# NativeRPC Flutter Example

Demonstrates:
- Flutter -> Native RPC calls (sync & async) and `counter.countChanged` event stream via `native_rpc_flutter`
- iOS `@RPCServiceRegister("counter")` Swift macro and service discovery on devices, with explicit counter registration on the simulator for Flutter CLI builds
- Android `@RPCServiceRegister("counter")` + `@RPCServiceRegistryRoot` KSP auto-registration (`NativeRPCGeneratedServiceRegistry.registerAll()`)
- Native WebView integration (`WebViewNativeRPCConnection` on iOS, `WebViewNativeRPCBridge` on Android) hosting `examples/web-counter`

## Running

```bash
export PUB_HOSTED_URL="https://pub.flutter-io.cn"
flutter pub get
flutter run
```

To test the embedded WebView page, start the web demo in another terminal:

```bash
cd ../../../../../examples/web-counter
pnpm dev
```
