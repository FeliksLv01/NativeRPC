import {Platform} from 'react-native';
import NativeRPC from './NativeRPC';
import {SurfaceClient} from './client';

export {RPCError, SurfaceClient} from './client';

/** Pass the native tag of a mounted, non-collapsible view in the owning surface. */
export async function openNativeRPC(viewTag: number, syncServices: readonly string[] = []): Promise<SurfaceClient> {
  const platform = Platform.OS;
  if (platform !== 'ios' && platform !== 'android') throw new Error('NativeRPC requires iOS or Android');
  const scope = await NativeRPC.open(viewTag, syncServices);
  return new SurfaceClient(NativeRPC, scope, platform);
}
