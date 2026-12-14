// index.ts
// NativeRPC Web SDK
//
// Simple singleton API for WebView communication with native iOS/Android

import { NativeRPCError } from './errors';
import {
  NativeRPCRequest,
  NativeRPCResponse,
  NativeRPCNotification,
  EventHandler,
} from './types';
import {
  WebViewBridgeConnection,
  isNativeRPCAvailable as checkNativeRPCAvailable,
  waitForBridge as waitForBridgeFn,
} from './webview-bridge';

// Re-export utilities and types
export {
  WebViewBridgeConnection,
  isNativeRPCAvailable,
  getPlatform,
  waitForBridge,
  onBridgeReady,
} from './webview-bridge';
export type { Platform, WebViewBridgeConnectionOptions } from './webview-bridge';

export { NativeRPCError } from './errors';
export type {
  NativeRPCRequest,
  NativeRPCResponse,
  NativeRPCNotification,
  NativeRPCErrorObject,
  EventHandler,
  NativeRPCConnection,
} from './types';
export { NativeRPCErrorCode } from './types';

/**
 * Configuration options for NativeRPC
 */
export interface NativeRPCOptions {
  /** Timeout for RPC calls in milliseconds (default: 30000) */
  timeout?: number;
  /** Enable debug logging (default: false) */
  debug?: boolean;
  /** Handler name for iOS WKWebView (default: 'nativeRPC') */
  iosHandlerName?: string;
  /** JavaScript interface name for Android WebView (default: 'NativeRPC') */
  androidInterfaceName?: string;
  topOrigin?: string;
  allowedFrameOrigins?: readonly string[];
}

/**
 * Generate a unique ID
 */
function generateId(): string {
  return `${Date.now()}-${Math.random().toString(36).slice(2, 11)}`;
}

/**
 * Internal state for NativeRPC singleton
 */
interface NativeRPCState {
  connection: WebViewBridgeConnection | null;
  timeout: number;
  debug: boolean;
  iosHandlerName?: string;
  androidInterfaceName?: string;
  topOrigin?: string;
  allowedFrameOrigins?: readonly string[];
  disposed: boolean;
  pendingRequests: Map<
    string,
    {
      resolve: (response: NativeRPCResponse) => void;
      reject: (error: Error) => void;
      timeoutId: ReturnType<typeof setTimeout>;
    }
  >;
  eventHandlers: Map<string, Set<EventHandler>>;
  unsubscribeMessages: (() => void) | null;
}

const state: NativeRPCState = {
  connection: null,
  timeout: 30000,
  debug: false,
  disposed: false,
  pendingRequests: new Map(),
  eventHandlers: new Map(),
  unsubscribeMessages: null,
};

function log(...args: unknown[]): void {
  if (state.debug) {
    console.log('[NativeRPC]', ...args);
  }
}

function ensureConnection(): WebViewBridgeConnection {
  if (state.disposed) {
    throw NativeRPCError.connectionError('NativeRPC has been disposed');
  }

  if (!state.connection) {
    state.connection = new WebViewBridgeConnection({
      debug: state.debug,
      iosHandlerName: state.iosHandlerName,
      androidInterfaceName: state.androidInterfaceName,
      topOrigin: state.topOrigin,
      allowedFrameOrigins: state.allowedFrameOrigins,
    });
    setupMessageHandler();
  }

  return state.connection;
}

function setupMessageHandler(): void {
  if (!state.connection) return;

  state.unsubscribeMessages = state.connection.onMessage((message) => {
    handleMessage(message);
  });
}

function handleMessage(message: string): void {
  try {
    const json = JSON.parse(message);

    if (!('id' in json)) {
      handleNotification(json as NativeRPCNotification);
    } else {
      handleResponse(json as NativeRPCResponse);
    }
  } catch (e) {
    log('Error handling message:', e);
  }
}

function handleResponse(response: NativeRPCResponse): void {
  const pending = state.pendingRequests.get(response.id);
  if (pending) {
    clearTimeout(pending.timeoutId);
    state.pendingRequests.delete(response.id);
    pending.resolve(response);
  }
}

function handleNotification(notification: NativeRPCNotification): void {
  const handlers = state.eventHandlers.get(notification.method);
  if (handlers) {
    for (const handler of Array.from(handlers)) {
      try {
        handler(notification.params);
      } catch (e) {
        log('Error in event handler:', e);
      }
    }
  }
}

async function sendSubscribe(event: string, params?: Record<string, unknown>): Promise<void> {
  const connection = ensureConnection();
  const request = {
    id: generateId(),
    method: 'rpc.subscribe' as const,
    params: { ...params, event },
  };

  try {
    await connection.send(JSON.stringify(request));
    log('Subscribed to event:', event);
  } catch (e) {
    log('Error subscribing to event:', e);
    throw e;
  }
}

async function sendUnsubscribe(event: string): Promise<void> {
  if (state.disposed || !state.connection) return;

  const request = {
    id: generateId(),
    method: 'rpc.unsubscribe' as const,
    params: { event },
  };

  try {
    await state.connection.send(JSON.stringify(request));
    log('Unsubscribed from event:', event);
  } catch (e) {
    log('Error unsubscribing from event:', e);
  }
}

/**
 * Simple singleton API for NativeRPC.
 *
 * @example
 * ```typescript
 * import { NativeRPC } from '@nativerpc/web';
 *
 * // Wait for bridge to be ready (important on Android)
 * await NativeRPC.ready();
 *
 * // Call a method
 * const result = await NativeRPC.call<number>('counter.increment');
 *
 * // Subscribe to events
 * NativeRPC.on('counter.countChanged', (data) => {
 *   console.log('Count changed:', data.count);
 * });
 *
 * // Unsubscribe
 * NativeRPC.off('counter.countChanged', handler);
 * ```
 */
export const NativeRPC = {
  /**
   * Initialize NativeRPC with optional configuration.
   * Safe to call again after `dispose()`.
   */
  init(options?: NativeRPCOptions): void {
    if (state.connection && !state.disposed) return;

    state.timeout = options?.timeout ?? 30000;
    state.debug = options?.debug ?? false;
    state.iosHandlerName = options?.iosHandlerName;
    state.androidInterfaceName = options?.androidInterfaceName;
    state.topOrigin = options?.topOrigin;
    state.allowedFrameOrigins = options?.allowedFrameOrigins;
    state.disposed = false;

    ensureConnection();
  },

  /**
   * Call a method on a native service.
   */
  async call<T = unknown>(method: string, params?: Record<string, unknown>): Promise<T> {
    const connection = ensureConnection();

    const request: NativeRPCRequest = {
      id: generateId(),
      method,
      ...(params !== undefined && { params }),
    };

    const requestStr = JSON.stringify(request);
    log('Sending request:', request);

    // Register pending entry BEFORE send() so synchronous callback delivery
    // from native bridges cannot race ahead of listener registration.
    let settleResolve!: (response: NativeRPCResponse) => void;
    let settleReject!: (error: Error) => void;
    const responsePromise = new Promise<NativeRPCResponse>((resolve, reject) => {
      settleResolve = resolve;
      settleReject = reject;
    });
    const timeoutId = setTimeout(() => {
      state.pendingRequests.delete(request.id);
      settleReject(NativeRPCError.timeout(`Method call ${method} timed out`));
    }, state.timeout);

    state.pendingRequests.set(request.id, {
      resolve: settleResolve,
      reject: settleReject,
      timeoutId,
    });

    let syncResponse: string | null;
    try {
      syncResponse = await connection.send(requestStr);
    } catch (error) {
      clearTimeout(timeoutId);
      state.pendingRequests.delete(request.id);
      throw error;
    }

    if (syncResponse) {
      clearTimeout(timeoutId);
      state.pendingRequests.delete(request.id);
      const response = JSON.parse(syncResponse) as NativeRPCResponse;
      log('Received sync response:', response);

      if (response.error) {
        throw NativeRPCError.fromErrorObject(response.error);
      }

      return response.result as T;
    }

    const response = await responsePromise;
    log('Received async response:', response);

    if (response.error) {
      throw NativeRPCError.fromErrorObject(response.error);
    }

    return response.result as T;
  },

  /**
   * Subscribe to an event.
   */
  on<T = unknown>(
    event: string,
    handler: EventHandler<T>,
    params?: Record<string, unknown>
  ): void {
    ensureConnection();

    let handlers = state.eventHandlers.get(event);
    const isFirstSubscriber = !handlers || handlers.size === 0;

    if (!handlers) {
      handlers = new Set();
      state.eventHandlers.set(event, handlers);
    }
    handlers.add(handler as EventHandler);

    if (isFirstSubscriber) {
      sendSubscribe(event, params).catch((e) => {
        log('Failed to subscribe:', e);
      });
    }
  },

  /**
   * Unsubscribe from an event.
   */
  off<T = unknown>(event: string, handler: EventHandler<T>): void {
    const handlers = state.eventHandlers.get(event);
    if (!handlers) return;

    handlers.delete(handler as EventHandler);

    if (handlers.size === 0) {
      state.eventHandlers.delete(event);
      sendUnsubscribe(event).catch((e) => {
        log('Failed to unsubscribe:', e);
      });
    }
  },

  /**
   * Check if running in a native WebView with NativeRPC support.
   */
  get isAvailable(): boolean {
    return checkNativeRPCAvailable();
  },

  /**
   * Wait for the native bridge to be ready.
   */
  ready(timeout?: number): Promise<void> {
    return waitForBridgeFn(timeout);
  },

  /**
   * Dispose NativeRPC and clean up resources.
   */
  dispose(): void {
    if (state.disposed) return;
    state.disposed = true;

    for (const [, pending] of state.pendingRequests) {
      clearTimeout(pending.timeoutId);
      pending.reject(NativeRPCError.connectionError('NativeRPC disposed'));
    }
    state.pendingRequests.clear();

    state.eventHandlers.clear();

    state.unsubscribeMessages?.();
    state.unsubscribeMessages = null;

    state.connection?.close();
    state.connection = null;
  },
};
