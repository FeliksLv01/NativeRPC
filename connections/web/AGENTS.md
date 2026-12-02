# NativeRPC Web Connection (`@nativerpc/web`)

WebView bridge client for JavaScript/TypeScript pages embedded inside iOS `WKWebView` (`WebViewNativeRPCConnection`) or Android `WebView` (`WebViewNativeRPCBridge`).

## Protocol & Bridge

- **Web -> Native**:
  - iOS: `window.webkit.messageHandlers.nativeRPC.postMessage(jsonString)`
  - Android: `window.NativeRPC.postMessage(jsonString)`
- **Native -> Web**: `window.__nativeRPCCallbacks?.onMessage?.(jsonString)` with `frameId` routing for iframes
- **Readiness**: `window.__nativeRPCBridgeReady` and `nativeRPCBridgeReady` DOM event

## Commands

```bash
pnpm --filter @nativerpc/web typecheck
pnpm --filter @nativerpc/web build
pnpm --filter @nativerpc/web test
```
