import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { parseContracts, renderContracts } from '../generate.ts';

// Opt-in Flutter integration test so pure Node contract tests stay fast and self-contained.
test('generated platform fields validate and filter real Flutter requests and nested DTOs', {
  skip: process.env.NATIVE_RPC_FLUTTER_TEST !== '1',
}, () => {
  const directory = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
  const root = path.resolve(
    process.env.NATIVE_RPC_FLUTTER_ROOT ?? path.resolve(directory, '../connections/flutter/native_rpc_flutter'),
  );
  const temporary = fs.mkdtempSync(path.join(root, '.codegen-runtime-'));
  try {
    const modules = parseContracts([path.join(directory, 'test/fixtures/documented.ts')]);
    fs.writeFileSync(path.join(temporary, 'fixture.dart'), renderContracts(modules, 'dart'));
    const native = parseContracts(['MathService.swift', 'MathService.kt'].map(name => path.join(directory, 'examples/native', name)));
    fs.writeFileSync(path.join(temporary, 'math.dart'), renderContracts(native, 'dart'));
    const file = path.join(temporary, 'fixture_test.dart');
    fs.writeFileSync(file, `
import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:native_rpc_flutter/native_rpc_flutter.dart';
import '../test/support/fake_native.dart';
import 'fixture.dart';
import 'math.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late FakeNative native;
  late NativeRPCClient rpc;
  setUp(() {
    native = FakeNative()..install();
    rpc = NativeRPCClient.shared;
    native.result = (request) => request['params'];
  });
  tearDown(() async {
    debugDefaultTargetPlatformOverride = null;
    await rpc.dispose();
    native.uninstall();
  });
  test('native positional methods send arrays and require FFI for synchronous calls', () async {
    native.result = (request) => 7;
    expect(await MathRPCService.sum(5, 2), 7);
    expect(native.requests.single['params'], [5, 2]);
    expect(() => MathRPCService.sumSync(5, 2), throwsA(isA<NativeRPCError>().having((e) => e.code, 'code', -32004)));
    expect(native.requests, hasLength(1));
  });
  const file = FileRequest(name: 'report.pdf', kind: FileKind.file);
  test('iOS required field fails before any transport request', () async {
    debugDefaultTargetPlatformOverride = TargetPlatform.iOS;
    await expectLater(FilesRPCService.send(file),
      throwsA(isA<NativeRPCError>().having((e) => e.code, 'code', -32602)));
    expect(native.requests, isEmpty);
  });
  test('Android ignores iOS required field and filters a supplied value', () async {
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
    final result = await FilesRPCService.send(const FileRequest(
      name: 'report.pdf', kind: FileKind.file, presentation: 'present', newTask: false));
    expect(native.requests.single['params'], {'name': 'report.pdf', 'kind': 'file', 'newTask': false});
    expect(result.presentation, isNull);
    expect(result.newTask, isFalse);
    expect(file.toJson(), {'name': 'report.pdf', 'kind': 'file'});
  });
  test('iOS filters Android fields and decodes required result', () async {
    debugDefaultTargetPlatformOverride = TargetPlatform.iOS;
    final result = await FilesRPCService.send(const FileRequest(
      name: 'report.pdf', kind: FileKind.file, presentation: 'present', newTask: true));
    expect(native.requests.single['params'], {'name': 'report.pdf', 'kind': 'file', 'presentation': 'present'});
    expect(result.presentation, 'present');
    expect(result.newTask, isNull);
    expect(() => FileRequest.fromJson({'name': 'x', 'kind': 'file'}), throwsA(isA<NativeRPCError>()));
  });
  test('nested arrays apply the same platform rules', () {
    debugDefaultTargetPlatformOverride = TargetPlatform.android;
    expect(const Envelope(files: [file], appleFile: file, robotKind: FileKind.file).toJson(), {
      'files': [{'name': 'report.pdf', 'kind': 'file'}], 'robotKind': 'file'
    });
    expect(Envelope.fromJson({'files': [{'name': 'x', 'kind': 'file'}]}).files.single.presentation, isNull);
    debugDefaultTargetPlatformOverride = TargetPlatform.iOS;
    expect(() => const Envelope(files: [file]).toJson(), throwsA(isA<NativeRPCError>()));
    const apple = FileRequest(name: 'a', kind: FileKind.file, presentation: 'present');
    expect(const Envelope(files: [], appleFile: apple, robotKind: FileKind.file).toJson(), {
      'files': [], 'appleFile': {'name': 'a', 'kind': 'file', 'presentation': 'present'}
    });
  });
}
`);
    const format = spawnSync(process.env.DART ?? 'dart', ['format', '--page-width', '150', temporary], { cwd: root, encoding: 'utf8' });
    assert.equal(format.status, 0, format.stdout + format.stderr);
    const result = spawnSync(process.env.FLUTTER ?? 'flutter', ['test', '--no-pub', file], {
      cwd: root, encoding: 'utf8', timeout: 180000, maxBuffer: 5 * 1024 * 1024,
    });
    assert.equal(result.status, 0, result.stdout + result.stderr + (result.error ?? ''));
    const analyze = spawnSync(process.env.FLUTTER ?? 'flutter', ['analyze', '--no-pub', temporary], {
      cwd: root, encoding: 'utf8', timeout: 180000, maxBuffer: 5 * 1024 * 1024,
    });
    assert.equal(analyze.status, 0, analyze.stdout + analyze.stderr + (analyze.error ?? ''));
  } finally { fs.rmSync(temporary, { recursive: true, force: true }); }
});
