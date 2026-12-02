/**
 * Counter operation kind.
 */
export enum CounterOperation {
  increment = 'increment',
  decrement = 'decrement',
  add = 'add',
  reset = 'reset',
}

/**
 * Payload emitted whenever the counter value changes.
 */
export interface CountChangedPayload {
  /** Current counter value. */
  count: number;
  /** Value prior to the change. */
  previousCount: number;
  /** Operation that triggered this update. */
  operation: CounterOperation;
}

/**
 * Snapshot of counter statistics.
 */
export interface CounterStats {
  count: number;
  min: number;
  max: number;
  history: number[];
  operationCount: number;
}

/**
 * Counter RPC service contract.
 *
 * @shouldExport true
 * @serviceName counter
 */
export interface Counter {
  /** Version of the counter contract, readable on the calling thread. */
  getVersion(): string;

  /** Returns the current count. */
  getCount(): Promise<number>;

  /** Increments the count by one and returns the new value. */
  increment(): Promise<number>;

  /** Decrements the count by one and returns the new value. */
  decrement(): Promise<number>;

  /** Adds a signed delta to the counter. */
  add(params: { value: number }): Promise<number>;

  /** Resets the counter to zero. */
  reset(): Promise<void>;

  /** Returns aggregated counter statistics. */
  getStats(): Promise<CounterStats>;
}

/**
 * Counter RPC service events.
 *
 * @shouldExport true
 * @serviceName counter
 * @rpcKind events
 */
export interface CounterEvents {
  /** Fired whenever the counter changes. */
  countChanged(): CountChangedPayload;
}
