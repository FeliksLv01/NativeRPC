import type {TurboModule, CodegenTypes} from 'react-native';
import {TurboModuleRegistry} from 'react-native';

export interface Spec extends TurboModule {
  open(viewTag: CodegenTypes.Double, syncServices: ReadonlyArray<string>): Promise<string>;
  dispatch(scope: string, frame: string, synchronous: boolean): string;
  close(scope: string): Promise<void>;
  readonly onFrame: CodegenTypes.EventEmitter<Readonly<{scope: string; frame: string}>>;
}

export default TurboModuleRegistry.getEnforcing<Spec>('NativeRPC');
