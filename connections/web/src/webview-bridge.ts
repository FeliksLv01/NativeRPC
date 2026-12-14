// webview-bridge.ts
// NativeRPC Web Connection
//
// WebView Bridge connection for iOS (WKWebView) and Android (WebView)

import { NativeRPCConnection } from './types';

/**
 * Platform detection
 */
export type Platform = 'ios' | 'android' | 'unknown';

/**
 * Detect the current platform by checking for native bridge availability
 */
function detectPlatform(): Platform {
  if (typeof window === 'undefined') return 'unknown';
  
  // Check for iOS WKWebView
  if ((window as any).webkit?.messageHandlers?.nativeRPC) {
    return 'ios';
  }
  
  // Check for Android WebView
  if ((window as any).NativeRPC) {
    return 'android';
  }
  
  return 'unknown';
}

/**
 * Check if the bridge is already ready
 */
function isBridgeReady(): boolean {
  if (typeof window === 'undefined') return false;
  return (window as any).__nativeRPCBridgeReady === true;
}

/**
 * iOS WKWebView bridge interface
 */
interface WKWebViewBridge {
  webkit: {
    messageHandlers: {
      nativeRPC: {
        postMessage(message: string): void;
      };
    };
  };
}

/**
 * Android WebView bridge interface
 */
interface AndroidWebViewBridge {
  NativeRPC: {
    postMessage(message: string): string | void;
  };
}

/**
 * Global callback registry for async responses
 */
declare global {
  interface Window {
    __nativeRPCCallbacks?: {
      onMessage?: (message: string) => void;
      /** Registry of frame callbacks by frameId */
      frames?: Map<string, (message: string) => void>;
    };
    __nativeRPCBridgeReady?: boolean;
    /** Unique frame ID for this window/iframe */
    __nativeRPCFrameId?: string;
  }
}

/**
 * Generate a unique frame ID for this window/iframe
 */
function generateFrameId(): string {
  // Try to reuse existing frameId if page was reloaded
  if (typeof window !== 'undefined' && window.__nativeRPCFrameId) {
    return window.__nativeRPCFrameId;
  }
  
  const frameId = `frame-${Date.now()}-${Math.random().toString(36).slice(2, 9)}`;
  
  if (typeof window !== 'undefined') {
    window.__nativeRPCFrameId = frameId;
  }
  
  return frameId;
}

/**
 * Configuration options for WebViewBridgeConnection
 */
export interface WebViewBridgeConnectionOptions {
  /** Exact top-level origin for a cross-origin child. The parent must opt in too. */
  topOrigin?: string;
  /** Trusted cross-origin children allowed to receive their own replies. */
  allowedFrameOrigins?: readonly string[];

  /** 
   * Handler name for iOS WKWebView (default: 'nativeRPC')
   * This should match the name used in WKUserContentController.add(handler, name:)
   */
  iosHandlerName?: string;
  
  /**
   * JavaScript interface name for Android WebView (default: 'NativeRPC')
   * This should match the name used in webView.addJavascriptInterface(obj, name)
   */
  androidInterfaceName?: string;
  
  /**
   * Custom connection ID
   */
  id?: string;

  /**
   * Enable debug logging
   */
  debug?: boolean;
}

type Frames = Map<string, (message: string) => void>;

// Native delivers callbacks into the top window even when the request came from a child.
function registry(host: Window): Frames {
  const callbacks = host.__nativeRPCCallbacks ??= {};
  const frames = callbacks.frames ??= new Map();
  callbacks.onMessage ??= (message) => {
    let frameId: unknown;
    try {
      frameId = JSON.parse(message)?.frameId;
    } catch {
      // Preserve the legacy unframed message path.
    }
    if (typeof frameId === 'string' && frameId) {
      frames.get(frameId)?.(message);
    } else {
      frames.forEach((receive) => receive(message));
    }
  };
  return frames;
}

const registerFrame = 'nativerpc:register-frame';

function isExactOrigin(value: string): boolean {
  try {
    return value !== 'null' && new URL(value).origin === value;
  } catch {
    return false;
  }
}

function acceptChildFrames(host: Window, frames: Frames, origins: readonly string[]): () => void {
  const children = new Set<() => void>();
  const register = (event: MessageEvent) => {
    if (event.data?.type !== registerFrame || event.origin === 'null' || !origins.includes(event.origin)) return;
    const source = event.source;
    if (!source || source === host || (source as Window).top !== host) return;
    const { frameId } = event.data;
    const port = event.ports[0];
    if (!port || typeof frameId !== 'string' || !frameId || frames.has(frameId)) return;
    const forward = (message: string) => {
      // Do not broadcast unaddressed events or other frames' data across origins.
      try {
        if (JSON.parse(message)?.frameId === frameId) port.postMessage(message);
      } catch { /* Malformed frames have no trustworthy destination. */ }
    };
    const remove = () => {
      if (frames.get(frameId) === forward) frames.delete(frameId);
      port.close();
      children.delete(remove);
    };
    frames.set(frameId, forward);
    children.add(remove);
    port.onmessage = remove;
    port.postMessage(null);
  };
  host.addEventListener('message', register);
  return () => {
    host.removeEventListener('message', register);
    children.forEach((remove) => remove());
  };
}

/**
 * WebView Bridge connection for iOS (WKWebView) and Android (WebView).
 *
 * This connection allows web pages embedded in native WebViews to communicate
 * with the native NativeRPC host.
 *
 * ## iOS Setup (Swift)
 *
 * ```swift
 * import WebKit
 * import NativeRPCKit
 *
 * class ViewController: UIViewController {
 *     let webView: WKWebView = ...
 *     var connection: WebViewNativeRPCConnection?
 *
 *     override func viewDidLoad() {
 *         super.viewDidLoad()
 *         connection = WebViewNativeRPCConnection(webView: webView, rootViewController: self)
 *     }
 *
 *     deinit {
 *         Task { @MainActor [connection] in connection?.close() }
 *     }
 * }
 * ```
 *
 * ## Android Setup (Kotlin)
 *
 * ```kotlin
 * class MainActivity : AppCompatActivity() {
 *     private lateinit var webView: WebView
 *     private var bridge: WebViewNativeRPCBridge? = null
 *
 *     override fun onCreate(savedInstanceState: Bundle?) {
 *         super.onCreate(savedInstanceState)
 *         bridge = WebViewNativeRPCBridge(webView, activity = this).apply { attach() }
 *     }
 *
 *     override fun onDestroy() {
 *         bridge?.detach()
 *         super.onDestroy()
 *     }
 * }
 * ```
 *
 * ## Web Usage
 *
 * ```typescript
 * import { NativeRPC } from '@nativerpc/web';
 *
 * await NativeRPC.ready();
 *
 * // Call native method
 * const result = await NativeRPC.call('counter.increment', { step: 1 });
 *
 * // Subscribe to events
 * NativeRPC.on('counter.countChanged', (data) => {
 *   console.log('Count changed:', data);
 * });
 * ```
 */
export class WebViewBridgeConnection implements NativeRPCConnection {
  readonly id: string;
  readonly platform: Platform;
  /** Unique frame ID for this window/iframe */
  readonly frameId: string;
  
  private iosHandlerName: string;
  private androidInterfaceName: string;
  private debug: boolean;
  
  private messageHandlers = new Set<(message: string) => void>();
  private active = true;
  private unregister?: () => void;
  private registration?: Promise<boolean>;

  constructor(options: WebViewBridgeConnectionOptions = {}) {
    this.id = options.id ?? `webview-${Date.now()}`;
    this.frameId = generateFrameId();
    this.iosHandlerName = options.iosHandlerName ?? 'nativeRPC';
    this.androidInterfaceName = options.androidInterfaceName ?? 'NativeRPC';
    this.debug = options.debug ?? false;
    
    this.platform = detectPlatform();
    this.log('Detected platform:', this.platform);
    
    this.setupGlobalCallback(options);
  }

  private setupGlobalCallback(options: WebViewBridgeConnectionOptions): void {
    if (typeof window === 'undefined') return;
    const local = window;
    const top = local.top ?? local;
    const receive = (message: string) => this.handleIncomingMessage(message);
    const frames = registry(local);
    frames.set(this.frameId, receive);
    const cleanup = new Set<() => void>();
    const detach = () => {
      if (frames.get(this.frameId) === receive) frames.delete(this.frameId);
      cleanup.forEach((release) => release());
      local.removeEventListener?.('pagehide', onHide);
    };
    const onHide = (event: PageTransitionEvent) => { if (!event.persisted) this.close(); };
    local.addEventListener?.('pagehide', onHide);
    this.unregister = detach;

    if (top === local) {
      if (options.allowedFrameOrigins?.length) {
        cleanup.add(acceptChildFrames(top, frames, options.allowedFrameOrigins));
      }
      return;
    }

    try {
      const parentFrames = registry(top);
      parentFrames.set(this.frameId, receive);
      cleanup.add(() => {
        if (parentFrames.get(this.frameId) === receive) parentFrames.delete(this.frameId);
      });
    } catch {
      // Cross-origin frames cannot share JS objects. Bind a private port to an explicit origin.
      const origin = options.topOrigin;
      if (!origin || !isExactOrigin(origin)) {
        this.registration = Promise.resolve(false);
        return;
      }
      const { port1, port2 } = new MessageChannel();
      this.registration = new Promise<boolean>((resolve) => {
        const timer = setTimeout(() => this.close(), 5000);
        port1.onmessage = ({ data }) => {
          if (data === null) {
            clearTimeout(timer);
            resolve(true);
          } else if (typeof data === 'string') receive(data);
        };
        cleanup.add(() => {
          clearTimeout(timer);
          resolve(false);
          port1.postMessage(null);
          port1.close();
        });
        try {
          top.postMessage({ type: registerFrame, frameId: this.frameId }, origin, [port2]);
        } catch {
          port2.close();
          this.close();
        }
      });
    }
  }

  /**
   * Handle incoming message for this frame
   */
  private handleIncomingMessage(message: string): void {
    this.log('Received from native:', message);
    
    for (const handler of this.messageHandlers) {
      try {
        handler(message);
      } catch (e) {
        console.error('[NativeRPC] Error in message handler:', e);
      }
    }
  }

  get isActive(): boolean {
    return this.active && this.platform !== 'unknown';
  }

  /**
   * Send a message to native.
   * 
   * Automatically injects frameId into the message for routing responses back.
   * 
   * @returns Response string if native returns synchronously, null otherwise
   */
  async send(message: string): Promise<string | null> {
    if (!this.active) {
      throw new Error('Connection is closed');
    }

    if (this.registration && (!(await this.registration) || !this.active)) {
      throw new Error('NativeRPC frame registration failed');
    }
    // Inject frameId into the message
    const messageWithFrameId = this.injectFrameId(message);
    
    this.log('Sending to native:', messageWithFrameId);

    if (this.platform === 'ios') {
      return this.sendToiOS(messageWithFrameId);
    } else if (this.platform === 'android') {
      return this.sendToAndroid(messageWithFrameId);
    } else {
      throw new Error('No native bridge available. Are you running in a WebView?');
    }
  }
  
  /**
   * Inject frameId into an outgoing message
   */
  private injectFrameId(message: string): string {
    try {
      const parsed = JSON.parse(message);
      parsed.frameId = this.frameId;
      return JSON.stringify(parsed);
    } catch {
      // If parsing fails, return original message
      return message;
    }
  }

  private sendToiOS(message: string): null {
    const bridge = window as unknown as WKWebViewBridge;
    
    // Access handler dynamically to support custom names
    const handler = (bridge.webkit?.messageHandlers as any)?.[this.iosHandlerName];
    
    if (!handler) {
      throw new Error(`iOS handler '${this.iosHandlerName}' not found`);
    }
    
    // WKWebView message handlers are async, response comes via callback
    handler.postMessage(message);
    return null;
  }

  private sendToAndroid(message: string): string | null {
    // Access interface dynamically to support custom names
    const nativeInterface = (window as unknown as Record<string, AndroidWebViewBridge['NativeRPC'] | undefined>)[this.androidInterfaceName];
    
    if (!nativeInterface) {
      throw new Error(`Android interface '${this.androidInterfaceName}' not found`);
    }
    
    // Android can return synchronously
    const result = nativeInterface.postMessage(message);
    
    if (typeof result === 'string' && result.length > 0) {
      this.log('Sync response from Android:', result);
      return result;
    }
    
    return null;
  }

  onMessage(handler: (message: string) => void): () => void {
    this.messageHandlers.add(handler);
    
    return () => {
      this.messageHandlers.delete(handler);
    };
  }

  async ping(): Promise<boolean> {
    if (!this.active || this.platform === 'unknown') {
      return false;
    }
    
    try {
      // Send a ping request and check if native responds
      const request = JSON.stringify({ id: 'ping', method: 'rpc.ping', params: {} });
      await this.send(request);
      return true;
    } catch {
      return false;
    }
  }

  close(): void {
    if (!this.active) return;
    this.active = false;
    
    this.messageHandlers.clear();
    
    this.unregister?.();
    this.unregister = undefined;
  }

  private log(...args: unknown[]): void {
    if (this.debug) {
      console.log('[NativeRPC WebView]', ...args);
    }
  }
}

/**
 * Check if running in a native WebView with NativeRPC support
 */
export function isNativeRPCAvailable(): boolean {
  return detectPlatform() !== 'unknown';
}

/**
 * Get the current platform
 */
export function getPlatform(): Platform {
  return detectPlatform();
}

/**
 * Wait for the native bridge to be ready.
 *
 * On iOS, the bridge is typically available immediately (injected at document start).
 * On Android, the bridge may not be available until after the page starts loading,
 * so the native side dispatches a 'nativeRPCBridgeReady' event when ready.
 *
 * @param timeout Maximum time to wait in milliseconds (default: 5000)
 * @returns Promise that resolves when bridge is ready, or rejects on timeout
 *
 * @example
 * ```typescript
 * // Wait for bridge before making calls
 * await waitForBridge();
 * const result = await NativeRPC.call('service.method');
 * ```
 *
 * @example
 * ```typescript
 * // With timeout
 * try {
 *   await waitForBridge(3000);
 *   console.log('Bridge is ready');
 * } catch (e) {
 *   console.log('Not running in WebView or bridge not available');
 * }
 * ```
 */
export function waitForBridge(timeout: number = 5000): Promise<void> {
  return new Promise((resolve, reject) => {
    // If already ready, resolve immediately
    if (isBridgeReady() || isNativeRPCAvailable()) {
      resolve();
      return;
    }

    // Set up timeout
    const timeoutId = setTimeout(() => {
      window.removeEventListener('nativeRPCBridgeReady', onReady);
      reject(new Error(`Bridge not ready within ${timeout}ms. Are you running in a WebView?`));
    }, timeout);

    // Listen for ready event
    function onReady() {
      clearTimeout(timeoutId);
      window.removeEventListener('nativeRPCBridgeReady', onReady);
      resolve();
    }

    window.addEventListener('nativeRPCBridgeReady', onReady);
  });
}

/**
 * Register a callback to be called when the bridge is ready.
 *
 * This is an alternative to `waitForBridge()` for callback-style code.
 *
 * @param callback Function to call when bridge is ready
 * @returns Cleanup function to remove the listener
 *
 * @example
 * ```typescript
 * onBridgeReady(() => {
 *   console.log('Bridge is ready!');
 *   NativeRPC.call('service.method').then(console.log);
 * });
 * ```
 */
export function onBridgeReady(callback: () => void): () => void {
  // If already ready, call immediately
  if (isBridgeReady() || isNativeRPCAvailable()) {
    // Use setTimeout to ensure callback is always async
    setTimeout(callback, 0);
    return () => {};
  }

  // Listen for ready event
  function onReady() {
    window.removeEventListener('nativeRPCBridgeReady', onReady);
    callback();
  }

  window.addEventListener('nativeRPCBridgeReady', onReady);

  return () => {
    window.removeEventListener('nativeRPCBridgeReady', onReady);
  };
}
