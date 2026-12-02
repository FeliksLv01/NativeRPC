export interface ExecutionResult { value: string; }
/** @shouldExport true
 * @serviceName execution
 * @iosExecution background
 * @androidExecution background */
export interface Execution {
  calculate(params: { key: string }): Promise<ExecutionResult>;
  clear(): Promise<void>;
  /** @iosExecution main
   * @androidExecution main */
  show(): Promise<string>;
}
/** @shouldExport true
 * @serviceName inherited */
export interface Inherited {
  call(): Promise<void>;
}
