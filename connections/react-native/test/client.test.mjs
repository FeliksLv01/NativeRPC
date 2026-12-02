import assert from 'node:assert/strict';
import test from 'node:test';
import {SurfaceClient} from '../src/client.ts';

function harness() {
  const listeners = new Set();
  const requests = [];
  const emit = (scope, frame) => {
    for (const listener of listeners) listener({scope, frame: JSON.stringify(frame)});
  };
  const module = {
    dispatch(scope, raw, sync) {
      const {method, id} = JSON.parse(raw);
      requests.push(method);
      if (sync) return JSON.stringify({id, result: '1'});
      if (method !== 'pending') queueMicrotask(() => emit(scope, {id, result: 42}));
      return '';
    },
    async close() {},
    onFrame(fn) { listeners.add(fn); return {remove: () => listeners.delete(fn)}; },
  };
  return {open: id => new SurfaceClient(module, id, 'ios'), emit, requests};
}

test('sync return, isolated async replies and pending work on close', async () => {
  const h = harness();
  const first = h.open('first');
  const second = h.open('second');
  assert.equal(first.callSync('version'), '1');
  const pending = first.call('pending');
  h.emit('second', {id: '2', result: 'wrong scope'});
  await first.close();
  await assert.rejects(pending, {code: -32005});
  assert.throws(() => first.callSync('version'), {code: -32005});
  assert.equal(await second.call('value'), 42);
  await second.close();
});

test('concurrent listeners share one native subscription and release it on final removal', async () => {
  const h = harness();
  const client = h.open('page');
  const received = [];
  const [a, b] = await Promise.all([1, 2].map(n => client.subscribe('counter.changed', value => received.push([n, value]))));
  h.emit('other', {method: 'counter.changed', params: 9});
  h.emit('page', {method: 'counter.changed', params: 3});
  await a();
  await b();
  await a();
  assert.deepEqual(received, [[1, 3], [2, 3]]);
  assert.deepEqual(h.requests, ['rpc.subscribe', 'rpc.unsubscribe']);
  await client.close();
});

test('binary methods receive original values, dynamic methods and events still use JSON', async t => {
  const h = harness();
  const client = h.open('page');
  const params = {toJSON() { throw Error('Unexpected JSON encoding'); }};
  globalThis.__nativeRPCBinary = {
    hasMethod: (service, method, hash) => service === 'counter' && method === 'value' && hash !== 'stale',
    callSync(scope, service, method, input) {
      assert.deepEqual([scope, service, method], ['page', 'counter', 'value']);
      assert.equal(input, params);
      return input;
    },
    callAsync(...args) { return Promise.resolve(this.callSync(...args)); },
  };
  t.after(() => { delete globalThis.__nativeRPCBinary; });
  assert.equal(client.callSync('counter.value', params), params);
  assert.equal(await client.call('counter.value', params), params);
  assert.equal(await client.call('dynamic.value'), 42);
  assert.equal(await client.call('counter.value', undefined, 'stale'), 42);
  assert.equal(client.callSync('dynamic.version'), '1');
  const unsubscribe = await client.subscribe('counter.changed', () => {});
  await unsubscribe();
  assert.deepEqual(h.requests, ['dynamic.value', 'counter.value', 'dynamic.version', 'rpc.subscribe', 'rpc.unsubscribe']);
  await client.close();
});

test('closing a binary call rejects once and releases its native callback', async t => {
  const client = harness().open('page');
  let complete, cancelled = 0;
  globalThis.__nativeRPCBinary = {
    hasMethod: () => true,
    callAsync(scope, service, method, params, resolve) { complete = resolve; return () => ++cancelled; },
  };
  t.after(() => { delete globalThis.__nativeRPCBinary; });
  const pending = client.call('counter.value');
  await client.close();
  await assert.rejects(pending, {code: -32005});
  assert.equal(cancelled, 1);
  complete(42);
  assert.throws(() => client.callSync('counter.value'), {code: -32005});
});
