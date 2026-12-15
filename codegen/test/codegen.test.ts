import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync, spawnSync } from 'node:child_process';
import { parseContracts, renderContracts, createManifest, generate } from '../generate.ts';
import { scanContracts } from '../scan.ts';

function parse(source: string) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'nrpc-contract-'));
  const file = path.join(dir, 'contract.ts');
  fs.writeFileSync(file, source);
  try { return parseContracts([file]); } finally { fs.rmSync(dir, { recursive: true }); }
}
const fixture = `
export enum Mode { active = 'active', idle = 'paused' }
export interface Item { name: string; mode: Mode; tags: string[]; note?: string; }
/**
 * @shouldExport true
 * @serviceName sample
 */
export interface Sample { fetch(args: { key: string; enabled?: boolean }): Promise<Item>; clear(): Promise<void>; }
/**
 * @shouldExport true
 * @serviceName sample
 * @rpcKind events
 */
export interface SampleEvents { changed(): Item; }
`;

test('catalog metadata inherits per platform without changing any generated language', () => {
  const source = `
export interface Item {
  /** @minVersion ios 2.41.0 */
  title?: string;
  /** @internal */
  secret?: string;
}
/**
 * @shouldExport true
 * @serviceName sample
 * @internal
 * @minVersion ios 2.39.0
 * @minVersion android 2.39.0
 */
export interface Sample {
  /**
   * @platforms ios
   * @minVersion ios 2.40.0
   */
  fetch(params: Item): Promise<Item>;
  shared(params: Item): Promise<void>;
}
/**
 * @shouldExport true
 * @serviceName sample
 * @rpcKind events
 */
export interface SampleEvents { changed(): Item; }
`;
  const modules = parse(source);
  const manifest = createManifest(modules);
  const service = manifest.services[0];
  assert.equal(service.internal, true);
  assert.deepEqual(service.minVersion, { ios: '2.39.0', android: '2.39.0' });
  assert.deepEqual(service.methods[0].minVersion, { ios: '2.40.0' });
  assert.equal(service.methods[0].internal, true);
  assert.deepEqual(service.events[0].minVersion, service.minVersion);
  assert.equal(service.events[0].internal, true);
  assert.deepEqual(manifest.types.Item.fields![0].minVersion, { ios: '2.41.0' });
  assert.equal(manifest.types.Item.fields![1].internal, true);
  assert.equal(manifest.types.Item.internal, undefined);
  const baseline = parse(source.replace(/^.*@(?:minVersion|internal).*\n/gm, ''));
  for (const language of ['dart', 'swift', 'kotlin'] as const) {
    assert.equal(renderContracts(modules, language), renderContracts(baseline, language));
  }
});

test('invalid catalog declarations fail rather than silently dropping metadata', () => {
  const contract = (tags: string) => `/**\n * @shouldExport true\n * @serviceName sample\n${tags}\n */
    export interface Sample { call(): Promise<void>; }`;
  for (const tags of [
    ' * @minVersion ios 2.39',
    ' * @minVersion ios 02.39.0',
    ' * @minVersion webview 2.39.0',
    ' * @minVersion ios 2.39.0\n * @minVersion ios 2.40.0',
    ' * @platforms android\n * @minVersion ios 2.39.0',
    ' * @internal false',
  ]) assert.throws(() => parse(contract(tags)), /Invalid @/);
  assert.throws(() => parse(`/**
 * @shouldExport true
 * @serviceName sample
 * @minVersion ios 2.40.0
 */
export interface Sample {
  /** @minVersion ios 2.39.0 */
  call(): Promise<void>;
}`), /cannot precede/);
});

test('contract scan reads the consumer repository rather than the tool repository', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'nrpc-consumer-'));
  try {
    execFileSync('git', ['init', '-b', 'main', dir]);
    execFileSync('git', ['-C', dir, '-c', 'user.name=Test', '-c', 'user.email=test@example.com', 'commit', '--allow-empty', '-m', 'initial']);
    fs.writeFileSync(path.join(dir, 'contract.ts'), fixture);
    const config = path.join(dir, 'config.json');
    fs.writeFileSync(config, JSON.stringify({ source: ['contract.ts'], targets: {} }));
    const snapshot = scanContracts(config, { repo: 'consumer', sourceId: 'contracts' });
    assert.equal(snapshot.source.repo, 'consumer');
    assert.equal(snapshot.source.sourceId, 'contracts');
    assert.equal(snapshot.source.branch, 'main');
    assert.deepEqual(snapshot.source.files, ['contract.ts']);
    assert.equal(snapshot.source.complete, true);
    assert.match(snapshot.source.commit, /^[a-f0-9]{40}$/);
    assert.deepEqual(snapshot.manifest.services.map(service => service.name), ['sample']);
  } finally { fs.rmSync(dir, { recursive: true }); }
});

test('one typed contract renders DTOs, params, void and events for three languages', () => {
  const modules = parse(fixture);
  const dart = renderContracts(modules, 'dart');
  assert.match(dart, /static Future<Item> fetch\(SampleFetchParams params\)/);
  assert.match(dart, /Item\.fromJson\(nativeRPCObject\(result\)\)/);
  assert.match(dart, /Stream<Item> get changed/);
  assert.match(dart, /Mode\.fromValue/);
  assert.match(dart, /active\("active"\)/);
  assert.match(dart, /idle\("paused"\)/);
  assert.match(dart, /final List<String> tags/);
  assert.match(dart, /abstract final class SampleRPCService/);
  assert.match(dart, /NativeRPCClient.shared.call/);
  const swift = renderContracts(modules, 'swift');
  assert.match(swift, /protocol SampleRPCDefinition/);
  assert.match(swift, /func fetch\(_ params: SampleFetchParams\) async throws -> Item/);
  assert.match(swift, /Events\("changed"\)/);
  assert.match(swift, /func clear\(\) async throws\n/);
  assert.match(swift, /AsyncFunction\("clear"\) \{ \(\) async throws in/);
  assert.doesNotMatch(swift, /-> Void/);
  assert.match(swift, /service.sendEvent/);
  assert.match(swift, /^    case active$/m);
  assert.match(swift, /^    case idle = "paused"$/m);
  const kotlin = renderContracts(modules, 'kotlin');
  assert.match(kotlin, /suspend fun fetch\(params: SampleFetchParams\): Item/);
  assert.match(kotlin, /AsyncFunction<SampleFetchParams, Item>/);
  assert.match(kotlin, /@SerialName\("active"\) active\("active"\)/);
  assert.match(kotlin, /@SerialName\("paused"\) idle\("paused"\)/);
});

test('unsupported or incomplete types fail instead of generating dynamic clients', () => {
  assert.throws(() => parse('/** @shouldExport true */ export interface Bad { call(): Promise<any>; }'), /Unsupported/);
  assert.throws(() => parse('/** @shouldExport true */ export interface Bad { call(): Promise<string | number>; }'), /Unsupported union/);
  assert.throws(() => parse('export interface Bad { call(): Promise<Missing>; }'), /Missing/);
  assert.throws(() => parse('/** @shouldExport true */ export interface Bad { call<T>(): Promise<T>; }'), /Unsupported/);
  assert.throws(() => parse('export interface Item { name: string; action(): void; }'), /Unsupported/);
});

test('invalid paths and duplicate services fail generation', () => {
  const modules = parse(fixture);
  assert.throws(() => renderContracts([...modules, modules[0]], 'dart'), /Duplicate service/);
  assert.throws(() => createManifest([...modules, modules[0]]), /Duplicate service/);
  modules[0].customTags.serviceName = "bad'path";
  assert.throws(() => renderContracts(modules, 'dart'), /Invalid identifier/);
});

test('platform declarations filter native bindings and guard Dart calls and events', () => {
  const modules = parse(`
/**
 * @shouldExport true
 * @serviceName sample
 */
export interface Sample {
  shared(): Promise<void>;
  /** @platforms ios */
  apple(params: { value: string }): Promise<string>;
  /** @platforms android */
  robot(): Promise<void>;
}
/**
 * @shouldExport true
 * @serviceName sample
 * @rpcKind events
 * @platforms ios
 */
export interface SampleEvents { changed(): string; }
`);
  const swift = renderContracts(modules, 'swift');
  const kotlin = renderContracts(modules, 'kotlin');
  assert.match(swift, /func apple/);
  assert.doesNotMatch(swift, /robot/);
  assert.match(swift, /Events\("changed"\)/);
  assert.match(kotlin, /suspend fun robot/);
  assert.doesNotMatch(kotlin, /apple|SampleAppleParams|changed/);
  const dart = renderContracts(modules, 'dart');
  assert.match(dart, /defaultTargetPlatform != TargetPlatform.iOS/);
  assert.match(dart, /defaultTargetPlatform != TargetPlatform.android/);
  assert.match(dart, /Stream.error\(const NativeRPCError\(-32601/);
  assert.match(dart, /kIsWeb/);
});

test('service platform inheritance removes unsupported services and rejects invalid declarations', () => {
  const source = `
/**
 * @shouldExport true
 * @serviceName apple
 * @platforms ios
 */
export interface Apple { read(): Promise<string>; }
`;
  const modules = parse(source);
  assert.doesNotMatch(renderContracts(modules, 'kotlin'), /AppleRPC/);
  assert.match(renderContracts(modules, 'swift'), /AppleRPCDefinition/);
  assert.throws(() => parse(source.replace('@platforms ios', '@platforms windows')), /Invalid @platforms/);
  assert.throws(() => parse(source.replace('@platforms ios', '@platforms ios ios')), /Invalid @platforms/);
  assert.throws(() => parse(source.replace('@platforms ios', '@platforms')), /Invalid @platforms/);
  assert.throws(() => parse(source.replace('read():', '\n/** @platforms android */\nread():')), /Invalid @platforms/);
});

test('named parameter DTOs preserve contract names and are shared across methods', () => {
  const modules = parse(`
export interface FileRequest { name: string; size: string; }
/**
 * @shouldExport true
 * @serviceName files
 */
export interface Files {
  send(params: FileRequest): Promise<void>;
  preview(params: FileRequest): Promise<void>;
}
`);
  const dart = renderContracts(modules, 'dart');
  assert.match(dart, /send\(FileRequest params\)/);
  assert.match(dart, /preview\(FileRequest params\)/);
  assert.equal((dart.match(/final class FileRequest/g) ?? []).length, 1);
  assert.doesNotMatch(dart, /FilesSendParams|FilesPreviewParams/);
  assert.match(renderContracts(modules, 'swift'), /func send\(_ params: FileRequest\)/);
  assert.match(renderContracts(modules, 'kotlin'), /suspend fun send\(params: FileRequest\)/);
});

const documentedFixture = fs.readFileSync(new URL('./fixtures/documented.ts', import.meta.url), 'utf8');

test('documentation, examples, platform fields and reusable references reach all outputs', () => {
  const modules = parse(documentedFixture);
  const manifest = createManifest(modules);
  assert.equal(manifest.schemaVersion, 1);
  assert.equal(manifest.services[0].description, '文件能力');
  assert.equal(manifest.services[0].methods[0].deprecated, '请使用 preview');
  assert.deepEqual(manifest.services[0].methods[0].params, { $ref: '#/types/FileRequest' });
  assert.deepEqual(manifest.services[0].methods[0].result, { $ref: '#/types/FileRequest' });
  assert.equal(manifest.services[0].events[0].description, '文件变更');
  const fields = manifest.types.FileRequest.fields;
  assert.ok(fields);
  assert.deepEqual(fields[0].examples, ['report.pdf']);
  assert.deepEqual(fields[1].platforms, ['ios']);
  assert.equal(fields[1].required, true);
  assert.equal(fields[2].required, false);
  assert.equal(fields[2].type.nullable, true);
  assert.deepEqual(manifest.types.Envelope.fields![0].type.items, { $ref: '#/types/FileRequest' });
  assert.equal(manifest.types.FileKind.values![0].description, '普通文件');
  const swift = renderContracts(modules, 'swift');
  assert.match(swift, /let presentation: String/);
  assert.doesNotMatch(swift, /newTask/);
  const kotlin = renderContracts(modules, 'kotlin');
  assert.match(kotlin, /val newTask: Boolean\? = null/);
  assert.doesNotMatch(kotlin, /val presentation/);
  const dart = renderContracts(modules, 'dart');
  assert.match(dart, /final String\? presentation/);
  assert.doesNotMatch(dart, /required this.presentation/);
  assert.match(dart, /Missing required field: presentation/);
  assert.match(dart, /if \(_nativeRPCSupportsPlatform\(TargetPlatform.iOS\) && presentation != null\)/);
  for (const output of [swift, kotlin, dart]) {
    assert.match(output, /文件名/);
    assert.match(output, /Example: "report.pdf"/);
    assert.match(output, /Deprecated: 请使用 preview/);
  }
});

test('invalid field metadata and examples fail with actionable errors', () => {
  assert.throws(() => parse(documentedFixture.replace('@platforms ios', '@platforms windows')), /Invalid @platforms/);
  assert.throws(() => parse(documentedFixture.replace('@example "report.pdf"', '@example report.pdf')), /Invalid @example JSON/);
  assert.throws(() => parse(documentedFixture.replace('@example "report.pdf"', '@example 42')), /Invalid @example type/);
  assert.throws(() => parse(documentedFixture.replace('@example false', '@example "false"')), /Invalid @example type/);
  assert.throws(() => parse(documentedFixture.replace('"kind":"file"', '"kind":"unknown"')), /Invalid @example type/);
  assert.throws(() => parse(documentedFixture.replace('"presentation":"present",', '')), /Invalid @example type/);
  assert.throws(() => parse(documentedFixture.replace('"kind":"file"', '"kind":"file","unknown":1')), /Invalid @example type/);
  assert.throws(() => parse(documentedFixture.replace('@platforms ios', '@platforms ios ios')), /Invalid @platforms/);
  assert.throws(() => parse(documentedFixture.replace('export interface FileRequest', '/** @platforms ios */\nexport interface FileRequest')), /Invalid @platforms/);
});

test('multiline and repeated JSON examples keep their values and optional array fields', () => {
  const modules = parse(`
/**
 * @example {"names": ["a"]}
 * @example {
 *   "names": []
 * }
 */
export interface Result { names?: string[]; }
/**
 * @shouldExport true
 * @serviceName sample
 */
export interface Sample { read(): Promise<Result>; }
`);
  const manifest = createManifest(modules);
  assert.deepEqual(manifest.types.Result.examples, [{ names: ['a'] }, { names: [] }]);
  assert.deepEqual(manifest.types.Result.fields![0].type, { kind: 'array', items: { kind: 'string' }, nullable: true });
});

test('single-platform-only DTOs remain valid when native fields are all filtered', () => {
  const modules = parse(`
export interface Request {
  /** @platforms ios */
  value: string;
}
/**
 * @shouldExport true
 * @serviceName sample
 */
export interface Sample { send(params: Request): Promise<void>; }
`);
  assert.match(renderContracts(modules, 'kotlin'), /class Request\(\s*\)/);
  assert.doesNotMatch(renderContracts(modules, 'kotlin'), /data class Request/);
  assert.match(renderContracts(modules, 'swift'), /let value: String/);
});

test('imported DTOs retain metadata; check only compares committed targets and never writes artifacts', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'nrpc-manifest-'));
  try {
    fs.writeFileSync(path.join(dir, 'dto.ts'), `export interface Request {
/**
 * 文件名
 * @example "sample"
 * @platforms ios
 */
name: string;
}`);
    fs.writeFileSync(path.join(dir, 'service.ts'), `import { Request } from './dto';
/**
 * @shouldExport true
 * @serviceName sample
 */
export interface Sample { send(params: Request): Promise<void>; }`);
    const config = path.join(dir, 'config.json');
    fs.writeFileSync(config, JSON.stringify({ source: ['service.ts'], targets: { swift: 'out.swift' }, manifest: 'api.json' }));
    generate(config);
    const file = path.join(dir, 'api.json');
    const manifest = JSON.parse(fs.readFileSync(file, 'utf8'));
    assert.equal(manifest.types.Request.fields[0].description, '文件名');
    fs.unlinkSync(file);
    generate(config, true);
    assert.equal(fs.existsSync(file), false);
    fs.writeFileSync(file, '{}');
    generate(config, true);
    assert.equal(fs.readFileSync(file, 'utf8'), '{}');
    const swift = path.join(dir, 'out.swift');
    fs.writeFileSync(swift, '// stale');
    assert.throws(() => generate(config, true), /Generated drift.*out.swift/);
    assert.equal(fs.readFileSync(swift, 'utf8'), '// stale');
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});

test('service output groups keep bindings in their own modules and retain the complete manifest', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'nrpc-groups-'));
  try {
    fs.writeFileSync(path.join(dir, 'contract.ts'), fixture + `
/** @shouldExport true\n * @serviceName other */
export interface Other { ping(): Promise<string>; }
`);
    const config = {
      source: ['contract.ts'],
      targets: {
        swift: [
          { path: 'host/Host.swift', services: ['sample'] },
          { path: 'other/Other.swift', services: ['other'] },
        ],
        kotlin: { path: 'other/Other.kt', services: ['other'], kotlinPackage: 'com.example.other' },
        dart: 'all.dart',
      },
      manifest: 'manifest.json',
      kotlinPackage: 'com.example.host',
    };
    const configPath = path.join(dir, 'config.json');
    fs.writeFileSync(configPath, JSON.stringify(config));
    fs.mkdirSync(path.join(dir, 'host'), { recursive: true });
    const implementation = 'final class SampleRPCService { func definition() { OnDestroy { cleanup() } } }';
    fs.writeFileSync(path.join(dir, 'host/Service.swift'), implementation);
    generate(configPath);
    const host = fs.readFileSync(path.join(dir, 'host/Host.swift'), 'utf8');
    const other = fs.readFileSync(path.join(dir, 'other/Other.swift'), 'utf8');
    assert.match(host, /protocol SampleRPCDefinition/);
    assert.match(host, /Events\("changed"\)/);
    assert.match(host, /struct Item/);
    assert.doesNotMatch(host, /OtherRPC/);
    assert.match(other, /protocol OtherRPCDefinition/);
    assert.doesNotMatch(other, /SampleRPC|struct Item|changed/);
    assert.match(fs.readFileSync(path.join(dir, 'other/Other.kt'), 'utf8'), /package com.example.other/);
    assert.match(fs.readFileSync(path.join(dir, 'all.dart'), 'utf8'), /class OtherRPCService/);
    assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, 'manifest.json'), 'utf8')).services.map((s: { name: string }) => s.name), ['sample', 'other']);
    generate(configPath, true);
    assert.equal(fs.readFileSync(path.join(dir, 'host/Service.swift'), 'utf8'), implementation);
    for (const services of [['typo'], [], ['sample', 'sample']]) {
      config.targets.swift[0].services = services;
      fs.writeFileSync(configPath, JSON.stringify(config));
      assert.throws(() => generate(configPath), /Invalid target services/);
    }
    config.targets.swift[0].services = ['sample'];
    config.targets.swift[1].path = config.targets.swift[0].path;
    fs.writeFileSync(configPath, JSON.stringify(config));
    assert.throws(() => generate(configPath), /Duplicate output paths/);
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});

test('iOS execution chooses real DSL entries without changing Dart or Kotlin contracts', () => {
  const source = `
export interface Result { value: string; }
/** @shouldExport true
 * @serviceName execution
 * @iosExecution background */
export interface Execution {
  calculate(params: { key: string }): Promise<Result>;
  clear(): Promise<void>;
  /** @iosExecution main */
  show(): Promise<string>;
}
`;
  const modules = parse(source);
  const swift = renderContracts(modules, 'swift');
  assert.match(swift, /protocol ExecutionRPCBackgroundDefinition: AnyObject, Sendable/);
  assert.match(swift, /@MainActor var backgroundRPCImplementation/);
  assert.match(swift, /func calculate/);
  assert.match(swift, /try await backgroundImplementation.calculate/);
  assert.match(swift, /@MainActor func show/);
  assert.match(swift, /BackgroundAsyncFunction\("calculate"\) \{ @concurrent \(params: ExecutionCalculateParams\)/);
  assert.match(swift, /BackgroundAsyncFunction\("clear"\) \{ @concurrent \(\) async throws in/);
  assert.match(swift, /AsyncFunction\("show"\) \{ \(\) async throws -> String/);
  const baseline = parse(source.replace(/@iosExecution (main|background)/g, ''));
  assert.deepEqual(createManifest(modules), createManifest(baseline));
  for (const language of ['dart', 'kotlin'] as const) assert.equal(renderContracts(modules, language), renderContracts(baseline, language));
  assert.doesNotMatch(renderContracts(baseline, 'swift'), /BackgroundAsyncFunction|protocol ExecutionRPCDefinition: AnyObject, Sendable/);
});

test('invalid iOS execution declarations fail before generation', () => {
  for (const tags of ['@iosExecution worker', '@iosExecution main\n * @iosExecution background', '@platforms android\n * @iosExecution background']) {
    assert.throws(() => parse(`/** @shouldExport true\n * @serviceName sample\n * ${tags} */
export interface Sample { call(): Promise<void>; }`), /Invalid @iosExecution/);
  }
  assert.throws(() => parse(`export interface Params {
/** @iosExecution main */
key: string;
}
/** @shouldExport true\n * @serviceName sample */
export interface Sample { call(params: Params): Promise<void>; }`), /only valid/);
  assert.throws(() => parse(`/** @shouldExport true\n * @serviceName sample */
export interface Sample { call(): Promise<void>; }
/** @shouldExport true\n * @serviceName sample\n * @rpcKind events */
export interface SampleEvents {
/** @iosExecution background */
changed(): string;
}`), /not valid on events/);
});

test('Android execution inherits or overrides per method while unconfigured methods retain their caller', () => {
  const modules = parseContracts([path.join(import.meta.dirname, 'fixtures/execution.ts')]);
  const kotlin = renderContracts(modules, 'kotlin');
  assert.match(kotlin, /withContext\(Dispatchers.Default\)/);
  assert.match(kotlin, /withContext\(Dispatchers.Main.immediate\)/);
  const inherited = kotlin.slice(kotlin.indexOf('object InheritedRPCBinding'));
  assert.doesNotMatch(inherited, /withContext/);
  for (const service of createManifest(modules).services) {
    for (const method of service.methods) {
      assert.equal('iosExecution' in method, false);
      assert.equal('androidExecution' in method, false);
    }
  }
  for (const tags of ['@androidExecution unknown', '@androidExecution main\n * @androidExecution background', '@platforms ios\n * @androidExecution main']) {
    assert.throws(() => parse(`/** @shouldExport true\n * @serviceName sample\n * ${tags} */
export interface Sample { call(): Promise<void>; }`), /Invalid @androidExecution/);
  }
});

test('public Swift contracts expose DTO construction across pod boundaries without changing service inheritance', () => {
  const modules = parse(fixture);
  const swift = renderContracts(modules, 'swift', undefined, { swiftAccess: 'public' });
  assert.match(swift, /public struct Item:/);
  assert.match(swift, /public let note: String\?/);
  assert.match(swift, /public init\([\s\S]*?note: String\? = nil/);
  assert.match(swift, /public protocol SampleRPCDefinition: AnyObject/);
  assert.match(swift, /public static func definition\(_ implementation: any SampleRPCDefinition\)/);
  assert.match(swift, /public static func emitChanged/);
  assert.doesNotMatch(swift, /class SampleRPCService/);
  assert.doesNotMatch(renderContracts(modules, 'swift'), /public struct Item/);
});


test('Kotlin DTOs use generated serializers and preserve required and optional fields', () => {
  const modules = parse(`export interface Params { latitude: number; longitude: number; name?: string; }
/** @shouldExport true
 * @serviceName location */
export interface Location { open(params: Params): Promise<void>; }`);
  const kotlin = renderContracts(modules, 'kotlin');
  assert.match(kotlin, /@Serializable\ndata class Params/);
  assert.match(kotlin, /val latitude: Double,/);
  assert.match(kotlin, /paramsSerializer = serializer<Params>\(\)/);
  assert.match(kotlin, /resultSerializer = serializer<Unit>\(\)/);
  assert.doesNotMatch(kotlin, /NativeRPCRequired|com\.google\.gson/);
  assert.match(kotlin, /val name: String\? = null/);
});


test('Dart formatting is opt-in and default generation and CLI checks need no Dart SDK', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'nrpc-no-dart-'));
  const previous = process.env.DART;
  try {
    process.env.DART = path.join(dir, 'missing-dart-sdk');
    fs.writeFileSync(path.join(dir, 'contract.ts'), fixture);
    const config = { source: ['contract.ts'], targets: { dart: 'generated.dart' }, formatDart: false };
    const configPath = path.join(dir, 'config.json');
    const write = () => fs.writeFileSync(configPath, JSON.stringify(config));
    write();
    generate(configPath);
    generate(configPath, true);
    const original = fs.readFileSync(path.join(dir, 'generated.dart'), 'utf8');
    assert.match(original, /class SampleRPCService/);
    const cli = path.resolve(import.meta.dirname, '../generate.ts');
    const check = spawnSync(process.execPath, ['--experimental-strip-types', cli, '--config', configPath, '--check'], { encoding: 'utf8' });
    assert.equal(check.status, 0, check.stdout + check.stderr);
    const requested = spawnSync(process.execPath, ['--experimental-strip-types', cli, '--config', configPath, '--format-dart'], { encoding: 'utf8' });
    assert.notEqual(requested.status, 0);
    assert.match(requested.stderr, /Dart formatting was requested/);
    assert.throws(() => generate(configPath, true, { formatDart: true }), /Dart formatting was requested/);
    config.formatDart = true;
    write();
    assert.throws(() => generate(configPath), /Dart formatting was requested/);
    assert.equal(fs.readFileSync(path.join(dir, 'generated.dart'), 'utf8'), original);
    fs.writeFileSync(configPath, JSON.stringify({ ...config, formatDart: 'true' }));
    assert.throws(() => generate(configPath), /formatDart must be a boolean/);
  } finally {
    if (previous === undefined) delete process.env.DART;
    else process.env.DART = previous;
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('caller-thread contract generates a direct TS return and native Function handlers', () => {
  const modules = parse(fixture.replace('clear(): Promise<void>', 'version(): string'));
  const ts = renderContracts(modules, 'typescript');
  assert.match(ts, /version\(\): string/);
  assert.match(ts, /callSync\('sample.version'\)/);
  assert.match(ts, /async fetch\(params: SampleFetchParams\): Promise<Item>/);
  assert.match(renderContracts(modules, 'swift'), /\bFunction\("version"\)/);
  assert.match(renderContracts(modules, 'kotlin'), /\bFunction<String>/);
  assert.equal(createManifest(modules).services[0].methods.find(m => m.name === 'version')?.synchronous, true);
});

test('binaryCodec is enabled by default for Swift, Dart and Kotlin and can be disabled', () => {
  const modules = parse(fixture.replace('clear(): Promise<void>', 'version(): string'));
  const swift = renderContracts(modules, 'swift');
  const dart = renderContracts(modules, 'dart');

  assert.match(swift, /enum Mode: String, Codable, Sendable, NativeRPCBinaryCodable/);
  assert.match(swift, /struct Item: Codable, Sendable, NativeRPCBinaryCodable/);
  assert.match(swift, /try Optional<Bool>\(fromBinary: &reader\)/);
  assert.match(swift, /init\(fromBinary reader: inout NativeRPCBinaryReader\) throws/);
  assert.match(swift, /func encodeBinary\(to writer: NativeRPCBinaryWriter\)/);

  assert.match(dart, /import 'dart:typed_data';/);
  assert.match(dart, /factory Item\.fromBinary\(NativeRPCBinaryReader reader\)/);
  assert.match(dart, /void encodeBinary\(NativeRPCBinaryWriter writer\)/);
  assert.match(dart, /Uint8List toBinary\(\)/);
  assert.match(dart, /final ffi = NativeRPCFFIClient\.shared;/);
  assert.match(dart, /await ffi\.callBinaryAsync\('sample', 'fetch', params\.toBinary\(\)\)/);
  assert.match(dart, /static String versionSync\(\)/);
  assert.match(dart, /ffi\.callBinarySync\('sample', 'version'\)/);

  const kotlin = renderContracts(modules, 'kotlin');
  assert.match(kotlin, /NativeRPCBinaryCodec<Mode> = NativeRPCBinaryCodec.enumCodec/);
  assert.match(kotlin, /NativeRPCBinaryCodec<Item> = NativeRPCBinaryCodec.of/);
  assert.match(kotlin, /NativeRPCBinaryCodec.nullable\(NativeRPCBinaryCodec.BOOLEAN\)/);
  assert.match(kotlin, /binaryParamsCodec = SampleFetchParams.BINARY_CODEC/);
  assert.match(kotlin, /binaryResultCodec = Item.BINARY_CODEC/);
  assert.match(kotlin, /binaryParamsCodec = NativeRPCBinaryCodec.UNIT/);
  assert.match(kotlin, /binaryResultCodec = NativeRPCBinaryCodec.STRING/);

  assert.doesNotMatch(renderContracts(modules, 'kotlin', undefined, { binaryCodec: false }), /BinaryCodec|BINARY_CODEC|binaryParamsCodec/);
  // Explicit opt-out restores JSON-only output
  assert.doesNotMatch(renderContracts(modules, 'swift', undefined, { binaryCodec: false }), /NativeRPCBinaryCodable/);
  assert.doesNotMatch(renderContracts(modules, 'dart', undefined, { binaryCodec: false }), /NativeRPCFFIClient|fromBinary/);
});

test('cpp header compiles, interns DTO fields and hashes the projected wire layout', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'nrpc-cpp-'));
  try {
    const source = fixture.replace('clear():', 'version(): string; sum(a: number, b: number): number; clear():')
      .replace('note?: string;', 'note?: string;\n/** @platforms ios */\n title: string;');
    fs.writeFileSync(path.join(dir, 'service.ts'), source);
    const config = path.join(dir, 'config.json');
    fs.writeFileSync(config, JSON.stringify({source: ['service.ts'], targets: {typescript: 'client.ts', cpp: [
      {path: 'NativeRPCSchema.generated.hpp'}, {path: 'android.hpp', platform: 'android'}
    ]}}));
    generate(config);
    generate(config, true);
    const ios = fs.readFileSync(path.join(dir, 'NativeRPCSchema.generated.hpp'), 'utf8');
    const android = fs.readFileSync(path.join(dir, 'android.hpp'), 'utf8');
    const hash = (header: string) => header.match(/"sample\.fetch"[^\n]+(0x[0-9a-f]{16}ULL)/)![1];
    const client = fs.readFileSync(path.join(dir, 'client.ts'), 'utf8');
    assert.ok(client.includes(`'sample.fetch', params, this.client.platform === 'ios' ? '${hash(ios).slice(2,-3)}' : '${hash(android).slice(2,-3)}'`));
    assert.match(client, /'sample.version', undefined, '[0-9a-f]{16}'/);
    assert.notEqual(hash(android), hash(ios));
    assert.match(ios, /"title"/);
    assert.doesNotMatch(android, /"title"/);
    assert.notEqual(hash(renderContracts(parse(source.replace("'paused'", "'idle'")), 'cpp')), hash(ios));
    assert.notEqual(hash(renderContracts(parse(source.replace('note?:', 'note:')), 'cpp')), hash(ios));
    const adapter = path.resolve(import.meta.dirname, '../../connections/react-native');
    const exe = path.join(dir, 'golden');
    execFileSync('clang++', ['-std=c++17', '-Wall', '-Wextra', '-Werror', '-DNRPC_TEST_SCHEMA',
      '-I', dir, '-I', path.join(adapter, 'cpp'), path.join(adapter, 'test/binary_buffer_test.cpp'), '-o', exe]);
    execFileSync(exe);
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
});
