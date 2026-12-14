# NativeRPC WebView frame routing

Native responses arrive at the top window. Same-origin frames register their callback there
automatically, even if the child initializes first. Use one connection per window and call
`NativeRPC.dispose()` when replacing it.

For a cross-origin iframe, initialize the parent **before** loading the iframe and explicitly
list each trusted child origin. Configure the exact top-level origin in the child.

```ts
// Top window at https://app.example
NativeRPC.init({ allowedFrameOrigins: ['https://widget.example'] });

// In the iframe at https://widget.example
NativeRPC.init({ topOrigin: 'https://app.example' });
```

Both windows need the Web SDK and the child needs access to the native bridge. A private
MessageChannel routes replies carrying the child's frameId. Untargeted events stay within
the same origin. The bridge rejects missing or wildcard top origins. Registration times out
after five seconds. Close the old connection before replacing either page.
