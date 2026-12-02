/**
 * @shouldExport true
 * @serviceName counter
 */
export interface Counter {
  getVersion(): string;
  increment(): Promise<number>;
  getValue(): Promise<number>;
}

/**
 * @shouldExport true
 * @serviceName counter
 * @rpcKind events
 */
export interface CounterEvents {
  countChanged(): CountChanged;
}
export interface CountChanged { count: number }
