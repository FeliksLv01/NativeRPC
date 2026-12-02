import type { CodegenConfig, Snapshot } from './types.ts';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';
import { parseContracts, createManifest } from './generate.ts';

const directory = path.dirname(fileURLToPath(import.meta.url));

export function scanContracts(configPath: string, options: { repo?: string; sourceId?: string } = {}): Snapshot {
  const configFile = fs.realpathSync(configPath);
  const base = path.dirname(configFile);
  const config = JSON.parse(fs.readFileSync(configPath, 'utf8')) as CodegenConfig;
  if (!Array.isArray(config.source) || !config.source.length || config.source.some(file => typeof file !== 'string')) {
    throw Error('Scan requires a nonempty config.source list');
  }
  const files = config.source.map(file => fs.realpathSync(path.resolve(base, file)));
  // No generated-code input, filesystem output, formatter or network operation.
  const manifest = createManifest(parseContracts(files));
  const git = (args: string[]) => execFileSync('git', ['-C', base, ...args], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
  const root = fs.realpathSync(git(['rev-parse', '--show-toplevel']));
  const repo = options.repo ?? path.basename(root);
  const sourceId = options.sourceId ?? 'native-rpc-contracts';
  if (!repo.trim() || !sourceId.trim()) throw Error('repo and sourceId must not be empty');
  const relative = (file: string) => path.relative(root, file).split(path.sep).join('/');
  if ([configFile, ...files].some(file => relative(path.resolve(file)).startsWith('../'))) {
    throw Error('Scan config and source files must belong to the same repository');
  }
  return {
    // Upload envelope version is independent from manifest.schemaVersion.
    schemaVersion: 1,
    source: {
      repo, sourceId, branch: git(['rev-parse', '--abbrev-ref', 'HEAD']), commit: git(['rev-parse', 'HEAD']),
      dirty: Boolean(git(['status', '--porcelain', '--untracked-files=normal'])),
      config: relative(configFile), files: files.map(relative), complete: true,
    },
    manifest,
  };
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const args = process.argv.slice(2);
  const options: Record<string, string> = {};
  const supported = new Set(['--config', '--repo', '--source-id', '--output']);
  for (let i = 0; i < args.length; i += 2) {
    if (!supported.has(args[i]) || !args[i + 1] || args[i + 1].startsWith('--') || options[args[i]] !== undefined) {
      throw Error('Usage: node scan.ts [--config path] [--repo id] [--source-id id] [--output path]');
    }
    options[args[i]] = args[i + 1];
  }
  const snapshot = scanContracts(path.resolve(options['--config'] ?? path.resolve('native-rpc/config.json')), {
    repo: options['--repo'], sourceId: options['--source-id'],
  });
  const json = `${JSON.stringify(snapshot, null, 2)}\n`;
  if (options['--output']) {
    const output = path.resolve(options['--output']);
    if (fs.existsSync(output)) throw Error(`Refusing to overwrite existing file: ${output}`);
    fs.writeFileSync(output, json, { flag: 'wx' });
  } else process.stdout.write(json);
}
