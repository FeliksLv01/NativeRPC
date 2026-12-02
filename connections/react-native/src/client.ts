export interface RuntimeModule {
  open(viewTag: number, syncServices: readonly string[]): Promise<string>;
  dispatch(scope: string, frame: string, synchronous: boolean): string;
  close(scope: string): Promise<void>;
  onFrame(callback: (event: {scope: string; frame: string}) => void): {remove(): void};
}

export class RPCError extends Error {
  readonly code: number;
  readonly data?: unknown;

  constructor(code: number, message: string, data?: unknown) {
    super(message);
    this.code = code;
    this.data = data;
  }
}

function rpcError(error: unknown): unknown {
  if (error instanceof Error && !(error instanceof RPCError) && 'code' in error && typeof error.code === 'number') {
    return new RPCError(error.code, error.message);
  }
  return error;
}

interface BinaryBridge {
  hasMethod(service: string, method: string, layoutHash?: string): boolean;
  callSync(scope: string, service: string, method: string, params?: object): unknown;
  callAsync(scope: string, service: string, method: string, params: object | undefined,
    resolve: (value: unknown) => void, reject: (error: Error) => void): Promise<unknown> | (() => void) | void;
}

function binaryRoute(qualified: string, layoutHash?: string) {
  const binary = (globalThis as typeof globalThis & {__nativeRPCBinary?: BinaryBridge}).__nativeRPCBinary;
  const dot = qualified.indexOf('.');
  if (!binary || dot < 1) return;
  const service = qualified.slice(0, dot), method = qualified.slice(dot + 1);
  if (service !== 'rpc' && binary.hasMethod(service, method, layoutHash)) return {binary, service, method};
}

interface Frame {
  id?: string;
  method?: string;
  result?: unknown;
  params?: unknown;
  closed?: boolean;
  error?: {code: number; message: string; data?: unknown};
}

function result<T>(frame: Frame): T {
  if (frame.error) throw new RPCError(frame.error.code, frame.error.message, frame.error.data);
  return frame.result as T;
}

type Pending = {resolve(frame: Frame): void; reject(error: Error): void};
type Listener = (payload: unknown) => void;

export class SurfaceClient {
  private id = 0;
  private closed = false;
  private closePromise?: Promise<void>;
  private readonly pending = new Map<string, Pending>();
  private readonly listeners = new Map<string, Set<Listener>>();
  private readonly subscription: {remove(): void};
  private subscriptionQueue: Promise<unknown> = Promise.resolve();

  private readonly module: RuntimeModule;
  private readonly scope: string;
  readonly platform: 'ios' | 'android';

  constructor(module: RuntimeModule, scope: string, platform: 'ios' | 'android') {
    this.module = module;
    this.scope = scope;
    this.platform = platform;
    this.subscription = this.module.onFrame(({scope, frame}) => {
      if (scope !== this.scope || this.closed) return;
      const message: Frame = JSON.parse(frame);
      if (message.closed) this.disconnect();
      else if (message.id !== undefined) this.pending.get(message.id)?.resolve(message);
      else if (message.method) {
        for (const listener of this.listeners.get(message.method) ?? []) listener(message.params);
      }
    });
  }

  private ensureOpen() {
    if (this.closed) throw new RPCError(-32005, 'Surface connection closed');
  }

  callSync<T>(method: string, params?: object, layoutHash?: string): T {
    this.ensureOpen();
    const route = binaryRoute(method, layoutHash);
    if (route) {
      try { return route.binary.callSync(this.scope, route.service, route.method, params) as T; }
      catch (error) { throw rpcError(error); }
    }
    const id = String(++this.id);
    return result<T>(JSON.parse(this.module.dispatch(this.scope, JSON.stringify({id, method, params}), true)));
  }

  async call<T>(method: string, params?: object, layoutHash?: string): Promise<T> {
    this.ensureOpen();
    const id = String(++this.id);
    const route = binaryRoute(method, layoutHash);
    let cancel: (() => void) | undefined;
    let timer: ReturnType<typeof setTimeout> | undefined;
    try {
      const reply = await new Promise<Frame>((resolve, reject) => {
        this.pending.set(id, {resolve, reject});
        timer = setTimeout(() => reject(new RPCError(-32004, 'RPC timed out: ' + method)), 30000);
        if (route) {
          const accept = (value: unknown) => resolve({result: value});
          const operation = route.binary.callAsync(this.scope, route.service, route.method, params, accept, reject);
          if (typeof operation === 'function') cancel = operation;
          else if (operation) operation.then(accept, reject);
          return;
        }
        const immediate = this.module.dispatch(this.scope, JSON.stringify({id, method, params}), false);
        if (immediate) resolve(JSON.parse(immediate));
      });
      return result<T>(reply);
    } catch (error) {
      throw rpcError(error);
    } finally {
      clearTimeout(timer);
      this.pending.delete(id);
      cancel?.();
    }
  }

  private serialize<T>(work: () => Promise<T>): Promise<T> {
    const next = this.subscriptionQueue.then(work);
    this.subscriptionQueue = next.catch(() => {});
    return next;
  }

  subscribe<T>(event: string, listener: (payload: T) => void): Promise<() => Promise<void>> {
    return this.serialize(async () => {
      this.ensureOpen();
      const callbacks = this.listeners.get(event) ?? new Set<Listener>();
      const first = !callbacks.size;
      const callback: Listener = payload => listener(payload as T);
      callbacks.add(callback);
      this.listeners.set(event, callbacks);
      if (first) {
        try { await this.call('rpc.subscribe', {event}); }
        catch (error) { await this.close(); throw error; }
      }
      return () => this.serialize(async () => {
        if (this.closed || !callbacks.delete(callback) || callbacks.size) return;
        this.listeners.delete(event);
        try { await this.call('rpc.unsubscribe', {event}); }
        catch (error) { await this.close(); throw error; }
      });
    });
  }

  private disconnect() {
    this.closed = true;
    this.subscription.remove();
    this.listeners.clear();
    for (const pending of this.pending.values()) pending.reject(new RPCError(-32005, 'Surface connection closed'));
    this.pending.clear();
  }

  close(): Promise<void> {
    if (!this.closed) {
      this.disconnect();
      this.closePromise = this.module.close(this.scope);
    }
    return this.closePromise ?? Promise.resolve();
  }
}
