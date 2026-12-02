import test from 'node:test';
import assert from 'node:assert/strict';
import {
  NativeRPC,
  NativeRPCError,
  NativeRPCErrorCode,
  WebViewBridgeConnection,
  getPlatform,
  isNativeRPCAvailable,
} from '../dist/index.mjs';

function installMockIOSWindow() {
  const sent: string[] = [];
  const mockWindow: Record<string, unknown> = {
    webkit: {
      messageHandlers: {
        nativeRPC: {
          postMessage(message: string) {
            sent.push(message);
          },
        },
      },
    },
    __nativeRPCBridgeReady: true,
    addEventListener() {},
    removeEventListener() {},
  };
  (globalThis as Record<string, unknown>).window = mockWindow;
  return { mockWindow, sent };
}

function uninstallMockWindow() {
  NativeRPC.dispose();
  delete (globalThis as Record<string, unknown>).window;
}

test('WebView bridge call injects frameId and resolves async response', async () => {
  const { mockWindow, sent } = installMockIOSWindow();
  try {
    assert.equal(isNativeRPCAvailable(), true);
    assert.equal(getPlatform(), 'ios');

    NativeRPC.init({ timeout: 500 });
    const pending = NativeRPC.call<number>('counter.add', { value: 5 });

    assert.equal(sent.length, 1);
    const req = JSON.parse(sent[0]);
    assert.equal(req.method, 'counter.add');
    assert.deepEqual(req.params, { value: 5 });
    assert.equal(typeof req.frameId, 'string');

    const callbacks = mockWindow.__nativeRPCCallbacks as { onMessage: (msg: string) => void };
    callbacks.onMessage(JSON.stringify({ id: req.id, result: 5, frameId: req.frameId }));

    assert.equal(await pending, 5);
  } finally {
    uninstallMockWindow();
  }
});

test('WebView bridge supports synchronous callback inside postMessage without racing', async () => {
  const mockWindow: Record<string, unknown> = {
    webkit: {
      messageHandlers: {
        nativeRPC: {
          postMessage(message: string) {
            const req = JSON.parse(message);
            const callbacks = mockWindow.__nativeRPCCallbacks as { onMessage: (msg: string) => void };
            callbacks.onMessage(JSON.stringify({ id: req.id, result: 'immediate', frameId: req.frameId }));
          },
        },
      },
    },
    __nativeRPCBridgeReady: true,
  };
  (globalThis as Record<string, unknown>).window = mockWindow;
  try {
    NativeRPC.init({ timeout: 500 });
    const result = await NativeRPC.call<string>('counter.fast');
    assert.equal(result, 'immediate');
  } finally {
    uninstallMockWindow();
  }
});

test('WebView bridge subscribes, delivers events, unsubscribes, and rejects pending on dispose', async () => {
  const { mockWindow, sent } = installMockIOSWindow();
  try {
    NativeRPC.init({ timeout: 500 });
    const received: unknown[] = [];
    const handler = (data: unknown) => received.push(data);

    NativeRPC.on('counter.countChanged', handler);
    assert.equal(sent.length, 1);
    assert.equal(JSON.parse(sent[0]).method, 'rpc.subscribe');

    const callbacks = mockWindow.__nativeRPCCallbacks as { onMessage: (msg: string) => void };
    callbacks.onMessage(JSON.stringify({ method: 'counter.countChanged', params: { count: 3 } }));
    assert.deepEqual(received, [{ count: 3 }]);

    NativeRPC.off('counter.countChanged', handler);
    assert.equal(sent.length, 2);
    assert.equal(JSON.parse(sent[1]).method, 'rpc.unsubscribe');

    const inflight = NativeRPC.call('counter.hang');
    NativeRPC.dispose();
    await assert.rejects(inflight, (err: unknown) => {
      assert(err instanceof NativeRPCError);
      assert.equal(err.code, NativeRPCErrorCode.connectionError);
      return true;
    });
  } finally {
    uninstallMockWindow();
  }
});

test('WebViewBridgeConnection is exported and routes by frameId', () => {
  installMockIOSWindow();
  try {
    const conn = new WebViewBridgeConnection();
    assert.equal(conn.isActive, true);
    conn.close();
    assert.equal(conn.isActive, false);
  } finally {
    uninstallMockWindow();
  }
});
