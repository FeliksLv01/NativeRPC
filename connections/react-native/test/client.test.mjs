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
