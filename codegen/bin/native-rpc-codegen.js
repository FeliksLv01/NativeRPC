#!/usr/bin/env node
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const [command, ...args] = process.argv.slice(2);
if (command === '--help' || command === '-h' || command === undefined) {
  console.log(
    'Usage: native-rpc-codegen <generate|check|scan> [--config path] [options]\n' +
    'Default config: <cwd>/native-rpc/config.json\n' +
    'Dart formatting is opt-in: generate/check --format-dart (requires Dart SDK)'
  );
} else if (!['generate', 'check', 'scan'].includes(command)) {
  console.error(`Unknown command: ${command}`);
  process.exitCode = 1;
} else {
  const file = command === 'check' ? 'generate' : command;
  const result = spawnSync(
    process.execPath,
    [
      fileURLToPath(new URL(`../dist/${file}.js`, import.meta.url)),
      ...args,
      ...(command === 'check' ? ['--check'] : []),
    ],
    { stdio: 'inherit' },
  );
  if (result.error) console.error(result.error.message);
  process.exitCode = result.status ?? 1;
}
