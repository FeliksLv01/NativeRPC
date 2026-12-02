import React, {useEffect, useRef, useState} from 'react';
import {Button, Text, View, findNodeHandle} from 'react-native';
import {openNativeRPC, type SurfaceClient} from '../src';
import {CounterRPCService} from './CounterRPC';

export default function CounterScreen() {
  const anchor = useRef<React.ComponentRef<typeof View>>(null);
  const [tag, setTag] = useState<number | null>(null);
  const [service, setService] = useState<CounterRPCService>();
  const [version, setVersion] = useState('');
  const [count, setCount] = useState(0);
  const [eventCount, setEventCount] = useState<number>();
  const [error, setError] = useState('');

  useEffect(() => {
    if (tag === null) return;
    let active = true;
    let client: SurfaceClient | undefined;
    async function connect(viewTag: number) {
      client = await openNativeRPC(viewTag, ['counter']);
      if (!active) return client.close();
      const counter = new CounterRPCService(client);
      const version = counter.getVersion();
      await counter.onCountChanged(event => { if (active) setEventCount(event.count); });
      const initial = await counter.getValue();
      if (active) {
        setVersion(version);
        setCount(initial);
        setService(counter);
      }
    }
    connect(tag).catch(reason => { if (active) setError(String(reason)); });
    return () => { active = false; void client?.close(); };
  }, [tag]);

  return <View ref={anchor} collapsable={false} style={{padding: 48}}
      onLayout={() => setTag(findNodeHandle(anchor.current) ?? null)}>
    <Text>Version {version}</Text>
    <Text>Count {count}</Text>
    <Text>Event {eventCount ?? 'waiting'}</Text>
    <Button title="Increment" disabled={!service}
      onPress={() => service?.increment().then(setCount, reason => setError(String(reason)))} />
    {error ? <Text>{error}</Text> : null}
  </View>;
}
