import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import ts from 'typescript';
import { createManifest, generate, parseContracts, renderContracts } from '../generate.ts';
import { scanContracts } from '../scan.ts';

const examples = path.resolve(import.meta.dirname, '../examples/native');
const swift = path.join(examples, 'MathService.swift');
const kotlin = path.join(examples, 'MathService.kt');

function workspace(t: test.TestContext) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'nrpc-positional-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return (name: string, text: string) => {
    const file = path.join(dir, name);
    fs.writeFileSync(file, text);
    return file;
  };
}

test('native services produce one checked client and preserve sync dispatch and binary widths', async t => {
  const write = workspace(t);
  const config = write('config.json', JSON.stringify({ source: [swift, kotlin], targets: { typescript: 'client.ts', dart: 'client.dart', cpp: 'schema.hpp' } }));
  generate(config);
  generate(config, true);
  const modules = parseContracts([swift, kotlin]);
  const manifest = createManifest(modules);
  assert.deepEqual(manifest, scanContracts(path.join(examples, 'config.json')).manifest);
  assert.equal(manifest.services.length, 1);
  const [, sum, echo] = manifest.services[0].methods;
  assert.deepEqual(sum.platforms, ['ios', 'android']);
  assert.equal(sum.synchronous, true);
  assert.equal(echo.synchronous, undefined);
  assert.equal(sum.params?.kind, 'tuple');
  assert.deepEqual(sum.params?.elements?.map(p => [p.name, p.type.wire]), [['a', 'int32'], ['b', 'int32']]);
  const output = (file: string) => fs.readFileSync(path.join(path.dirname(config), file), 'utf8');
  assert.match(output('client.dart'), /static int sumSync\(int a, int b\)/);
  assert.match(output('client.dart'), /\.\.writeInt32\(a\)\.\.writeInt32\(b\)/);
  assert.match(output('schema.hpp'), /TypeKind::Arguments/);
  const js = ts.transpile(output('client.ts'), { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 });
  const { MathRPCService } = await import('data:text/javascript,' + encodeURIComponent(js));
  const client = new MathRPCService({
    callSync(method: string, args: number[], hash: string) {
      assert.equal(method, 'math.sum');
      assert.match(hash, /^[a-f0-9]{16}$/);
      assert.deepEqual(args, [7, 4]);
      return args[0] + args[1];
    },
    async call(method: string, args: string[]) {
      assert.equal(method, 'math.echo');
      return args[0];
    },
  });
  assert.equal(client.sum(7, 4), 11);
  assert.equal(await client.echo('ok'), 'ok');
  assert.match(renderContracts(parseContracts([swift]), 'typescript'), /platform !== 'ios'/);
});

test('native RPC paths come only from the registration annotation', t => {
  const write = workspace(t);
  const registration = '@RPCServiceRegister("math")';
  const ios = fs.readFileSync(swift, 'utf8').replace('class MathService', 'class Arithmetic');
  const android = fs.readFileSync(kotlin, 'utf8').replace('class MathService', 'class Calculator');
  const renamed = write('Arithmetic.swift', ios);
  const named = write('Calculator.kt', android.replace(registration,
    '@RPCServiceRegister(connections = [NativeRPCConnectionType.FLUTTER], value = "math")'));
  const services = parseContracts([renamed, named]);
  assert.equal(services[0].customTags.serviceName, 'math');
  assert.equal(createManifest(services).services[0].methods[1].rpc, 'math.sum');
  assert.match(renderContracts(services, 'typescript'), /callSync\('math.sum', \[a, b\]\)/);
  assert.match(renderContracts(services, 'dart'), /callBinarySync\('math', 'sum'/);
  for (const [file, source] of [['Invalid.swift', ios], ['Invalid.kt', android]]) {
    for (const invalid of ['', '@RPCServiceRegister', '@RPCServiceRegister("")', '@RPCServiceRegister("  ")', '@RPCServiceRegister(key)']) {
      assert.throws(() => parseContracts([write(file, source.replace(registration, invalid))]), /@RPCServiceRegister/);
    }
  }
});

test('native parsing rejects mismatched platforms and ambiguous types before writing', t => {
  const write = workspace(t);
  const source = fs.readFileSync(kotlin, 'utf8');
  for (const replacement of ['a: Long, b: Long', 'b: Int, a: Int']) {
    const file = write('Other.kt', source.replace('a: Int, b: Int', replacement));
    assert.throws(() => parseContracts([swift, file]), /signature mismatch for math.sum/);
  }
  assert.throws(() => parseContracts([swift, write('Async.kt', source.replace('Function("sum"', 'AsyncFunction("sum"'))]), /signature mismatch for math.sum/);
  assert.throws(() => parseContracts([write('Other.kt', source.replace('a + b', 'custom(a, b)'))]), /Other.kt:\d+: Cannot determine scalar result/);
  assert.throws(() => parseContracts([swift, swift]), /Duplicate ios service/);
  assert.throws(() => parseContracts([swift, 'service.ts']), /separate configurations/);
  assert.throws(() => generate(write('bad.json', JSON.stringify({source: [swift], targets: {swift: 'bad.swift'}}))), /client targets only/);
  const explicit = write('Explicit.kt', source.replace('Function("sum") { a: Int, b: Int -> a + b }',
    'Function<Int, Int, Long>("sum") { a, b -> a.toLong() + b }'));
  assert.match(renderContracts(parseContracts([explicit]), 'dart'), /readInt64\(\);/);
});

test('contract-first scalar arguments stay ordered across JSON, FFI and native handlers', t => {
  const write = workspace(t);
  const parse = (method: string) => parseContracts([write('api.ts', `/**
 * @shouldExport true
 * @serviceName math
 */
export interface Math {
  ${method}
  echo(text: string): Promise<string>;
  reset(): void;
}
export interface Item { value: number; }`)]);
  const modules = parse('/** @example [2,3] */\n  sum(a: number, b: number): number;');
  assert.match(renderContracts(modules, 'swift'), /-> ServiceDefinition \{\s+ServiceDefinition\(elements:/);
  assert.match(renderContracts(modules, 'kotlin'), /: ServiceDefinition = serviceDefinition \{/);
  assert.match(renderContracts(modules, 'swift'), /Function\("sum"\) \{ \(a: Double, b: Double\) throws -> Double/);
  assert.match(renderContracts(modules, 'kotlin'), /Function\("sum"\) \{ a: Double, b: Double ->/);
  assert.match(renderContracts(modules, 'dart'), /\.\.writeDouble\(a\)\.\.writeDouble\(b\)/);
  assert.match(renderContracts(modules, 'typescript'), /callSync\('math.sum', \[a, b\]\)/);
  assert.match(renderContracts(modules, 'typescript'), /call\('math.echo', \[text\]\)/);
  assert.deepEqual(createManifest(modules).types, Object.create(null));
  const dto = parse('make(a: number, b: number): Item;');
  assert.match(renderContracts(dto, 'kotlin'), /binaryResultCodec = Item.BINARY_CODEC/);
  assert.throws(() => parse('/** @example [2] */\n  sum(a: number, b: number): number;'), /Invalid @example/);
  assert.throws(() => parse('bad(x?: number): number;'), /required parameters/);
  assert.throws(() => parse('bad(x: { id: string }, y: number): number;'), /Unsupported positional/);
  assert.throws(() => parse('bad(' + Array.from({ length: 9 }, (_, i) => 'p' + i + ': number').join(', ') + '): void;'), /up to 8/);
});
