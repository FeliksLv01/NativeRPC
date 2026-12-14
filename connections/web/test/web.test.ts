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

test('top window routes to same-origin child even when the child initializes first', async () => {
  const { mockWindow: top } = installMockIOSWindow();
  const { mockWindow: child, sent } = installMockIOSWindow();
  child.top = top;
  const frame = new WebViewBridgeConnection();
  const messages: string[] = [];
  frame.onMessage((message) => messages.push(message));
  await frame.send('{"id":"1","method":"test.echo"}');
  (globalThis as Record<string, unknown>).window = top;
  const main = new WebViewBridgeConnection();
  try {
    const wrongFrame: string[] = [];
    main.onMessage((message) => wrongFrame.push(message));
    const callbacks = top.__nativeRPCCallbacks as { onMessage: (message: string) => void };
    const reply = JSON.stringify({ id: '1', frameId: JSON.parse(sent[0]).frameId, result: 1 });
    callbacks.onMessage(reply);
    assert.deepEqual(messages, [reply]);
    assert.deepEqual(wrongFrame, []);
    frame.close();
    callbacks.onMessage(reply);
    assert.equal(messages.length, 1);
  } finally {
    main.close();
    frame.close();
    uninstallMockWindow();
  }
});

test('cross-origin frame must register a private port with an allowed top window', async () => {
  const { mockWindow: top } = installMockIOSWindow();
  let register!: (event: any) => void;
  top.addEventListener = (name: string, handler: typeof register) => { if (name === 'message') register = handler; };
  const main = new WebViewBridgeConnection({ allowedFrameOrigins: ['https://child.example'] });
  const { mockWindow: child, sent } = installMockIOSWindow();
  const callbacks = top.__nativeRPCCallbacks as { onMessage: (message: string) => void; frames: Map<string, unknown> };
  child.postMessage = () => {};
  child.top = new Proxy(top, {
    get(_, key) {
      if (key === 'postMessage') return (data: unknown, origin: string, ports: MessagePort[]) => {
        assert.equal(origin, 'https://top.example');
        const source = { top, postMessage() {} };
        register({ data, origin: 'https://unknown.example', ports, source });
        assert.equal(callbacks.frames.size, 1);
        register({ data, origin: 'https://child.example', ports, source });
      };
      throw new Error('cross origin');
    },
  });
  const frame = new WebViewBridgeConnection({ topOrigin: 'https://top.example' });
  try {
    const reply = new Promise<string>((resolve) => frame.onMessage(resolve));
    await frame.send('{"id":"1","method":"test.echo"}');
    const response = JSON.stringify({ id: '1', frameId: JSON.parse(sent[0]).frameId, result: 7 });
    callbacks.onMessage('{"method":"other.event"}');
    callbacks.onMessage(response);
    assert.equal(await reply, response);
  } finally {
    frame.close();
    main.close();
    uninstallMockWindow();
  }
});

test('a cross-origin child cannot send before precise routing is configured', async () => {
  const { mockWindow, sent } = installMockIOSWindow();
  mockWindow.top = new Proxy({}, { get() { throw new Error('cross origin'); } });
  try {
    for (const topOrigin of [undefined, '*', 'null', 'https://top.example/path']) {
      const frame = new WebViewBridgeConnection({ topOrigin });
      await assert.rejects(frame.send('{"id":"1","method":"test.echo"}'), /registration failed/);
      frame.close();
    }
    assert.equal(sent.length, 0);
  } finally {
    uninstallMockWindow();
  }
});
