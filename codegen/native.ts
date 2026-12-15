import fs from 'node:fs';
import { createRequire } from 'node:module';
import type { SgNode } from '@ast-grep/napi';
import type { ContractField, ContractMethod, ContractModule, ContractType, Platform } from './types.ts';

const require = createRequire(import.meta.url);
let parser: typeof import('@ast-grep/napi') | undefined;
function nativeParser() {
  if (!parser) {
    const sg = require('@ast-grep/napi') as typeof import('@ast-grep/napi');
    sg.registerDynamicLanguage({ swift: require('@ast-grep/lang-swift'), kotlin: require('@ast-grep/lang-kotlin') });
    parser = sg;
  }
  return parser;
}

const children = (node: SgNode | undefined, kind: string) => node?.namedChildren().filter(n => n.is(kind)) ?? [];
const child = (node: SgNode | undefined, kind: string) => children(node, kind)[0];
const statements = (node?: SgNode) => child(node, 'statements')?.namedChildren().filter(n => !String(n.kind()).includes('comment')) ?? [];
const identifier = (node: SgNode) => child(node, 'simple_identifier')?.text();
function closure(call: SgNode) {
  const suffix = child(call, 'call_suffix');
  return child(child(suffix, 'annotated_lambda') ?? suffix, 'lambda_literal');
}

function scalar(name: string, platform: Platform): ContractType | undefined {
  if (name === 'String') return { kind: 'basicType', value: 'string' };
  if (name === (platform === 'ios' ? 'Bool' : 'Boolean')) return { kind: 'basicType', value: 'boolean' };
  if (name === 'Double') return { kind: 'basicType', value: 'number' };
  if (name === 'Int' || (platform === 'ios' && name === 'Int32')) return { kind: 'basicType', value: 'number', wire: 'int32' };
  if (name === (platform === 'ios' ? 'Int64' : 'Long')) return { kind: 'basicType', value: 'number', wire: 'int64' };
}

// Only infer single expressions whose result is independent of application symbols.
// In particular, never infer a wire width from the last line of a multi-statement body.
function inferResult(body: SgNode, params: ContractField[], platform: Platform): ContractType | undefined {
  const expressions = statements(body);
  if (expressions.length !== 1) return;
  const expr = expressions[0];
  const text = expr.text().replace(/^return\s+/, '').trim();
  if (/^"(?:[^"\\]|\\.)*"$/.test(text)) return scalar('String', platform);
  if (/^(true|false)$/.test(text)) return scalar(platform === 'ios' ? 'Bool' : 'Boolean', platform);
  if (/^-?\d+\.\d+$/.test(text)) return scalar('Double', platform);
  if (/^-?\d+$/.test(text) && Number(text) >= -2147483648 && Number(text) <= 2147483647) return scalar('Int', platform);
  if (platform === 'android' && /^-?\d+L$/.test(text)) return scalar('Long', platform);
  const param = (name: string) => params.find(p => p.name === name)?.type;
  const arithmetic = /^(\w+)\s*[-+*/%]\s*(\w+)$/.exec(text);
  if (arithmetic) {
    const left = param(arithmetic[1]), right = param(arithmetic[2]);
    if (left && JSON.stringify(left) === JSON.stringify(right)) return left;
  }
  return param(text);
}

function registrationName(annotation: SgNode, swift: boolean): string | undefined {
  if (swift) return /^@(?:\w+\.)*RPCServiceRegister\(\s*"([a-zA-Z]\w*)"\s*\)$/.exec(annotation.text())?.[1];

  // Kotlin also allows named arguments in either order and optional connections.
  const invocation = child(annotation, 'constructor_invocation');
  const args = children(child(invocation, 'value_arguments'), 'value_argument');
  const value = args.find(arg => identifier(arg) === 'value') ?? args[0];
  return value && /^(?:value\s*=\s*)?"([a-zA-Z]\w*)"$/.exec(value.text())?.[1];
}

function parseFile(file: string, platform: Platform): ContractModule[] {
  const swift = platform === 'ios';
  const root = nativeParser().parse(swift ? 'swift' : 'kotlin', fs.readFileSync(file, 'utf8')).root();
  function fail(node: SgNode, message: string): never {
    throw Error(`${file}:${node.range().start.line + 1}: ${message}`);
  }
  function method(call: SgNode, name: string, factory: string, suffix: SgNode): ContractMethod {
    const body = closure(call) ?? fail(call, 'Expected a trailing closure for ' + name);
    const signature = child(body, 'lambda_function_type');
    const generics = children(child(suffix, 'type_arguments'), 'type_projection').map(n => n.text());
    const vars = swift ? children(child(signature, 'lambda_function_type_parameters'), 'lambda_parameter')
      : children(child(body, 'lambda_parameters'), 'variable_declaration');
    if (vars.length > 8 || (generics.length && generics.length !== vars.length + 1)) fail(call, 'Expected 0–8 explicit parameters for ' + name);
    const parameters = vars.map((arg, i) => {
      const parts = /^([a-zA-Z]\w*)(?:\s*:\s*(\w+))?$/.exec(arg.text()) ?? fail(arg, 'Expected a named scalar parameter');
      const type = scalar(parts[2] ?? generics[i], platform) ?? fail(arg, 'Unsupported or missing parameter type in ' + arg.text());
      if (parts[2] && generics.length && parts[2] !== generics[i]) fail(arg, 'Parameter type disagrees with generic argument');
      return { name: parts[1], type };
    });
    const result = swift ? signature?.text().split('->')[1]?.trim() : generics.at(-1);
    const returnType = result === (swift ? 'Void' : 'Unit') || (swift && result === '()') ? null
      : result ? scalar(result, platform) : inferResult(body, parameters, platform);
    if (returnType === undefined) fail(call, `Cannot determine scalar result for ${name}. ${swift ? 'Declare the closure result with -> Type' : 'Specify generic parameter and result types'} or use a TypeScript contract.`);
    return { name, parameters, positional: !!parameters.length, returnType, isAsync: factory.endsWith('AsyncFunction'), platforms: [platform] };
  }

  const services: ContractModule[] = [];
  for (const cls of children(root, 'class_declaration')) {
    const annotation = child(cls, 'modifiers')?.namedChildren().find(n => /^@(?:\w+\.)*RPCServiceRegister\b/.test(n.text()));
    if (!annotation) continue;
    const serviceName = registrationName(annotation, swift);
    if (!serviceName) fail(annotation, 'Expected a literal service identifier in @RPCServiceRegister("counter")');
    const definition = children(child(cls, 'class_body'), 'function_declaration').find(n => identifier(n) === 'definition');
    if (!definition) fail(cls, 'Missing definition()');
    const body = child(definition, 'function_body');
    const syntaxError = body?.find({ rule: { kind: 'ERROR' } });
    if (syntaxError) fail(syntaxError, 'Cannot parse native definition. Check syntax or use a TypeScript contract.');
    const builder = child(body, 'call_expression');
    if (!swift && (!builder || identifier(builder) !== 'serviceDefinition')) {
      fail(definition, 'Expected definition() = serviceDefinition { ... }');
    }
    const methods: ContractMethod[] = [];
    for (const call of statements(swift ? body : closure(builder))) {
      const inner = child(call, 'call_expression') ?? call;
      const factory = identifier(inner) ?? '';
      if (!call.is('call_expression')) fail(call, 'Expected direct DSL calls in definition()');
      if (['OnCreate', 'OnDestroy', 'OnStartObserving', 'OnStopObserving', 'Constant'].includes(factory)) continue;
      if (!['Function', 'CallerFunction', 'AsyncFunction', 'BackgroundAsyncFunction'].includes(factory)) {
        fail(call, 'Unsupported native DSL entry. Use a TypeScript contract for events or custom bindings.');
      }
      const suffix = child(inner, 'call_suffix');
      const args = children(child(suffix, 'value_arguments'), 'value_argument');
      const name = args.length === 1 && /^"([a-zA-Z]\w*)"$/.exec(args[0].text())?.[1];
      if (!name) fail(call, 'Expected one literal name for ' + factory);
      if (methods.some(m => m.name === name)) fail(call, 'Duplicate method ' + name);
      methods.push(method(call, name, factory, suffix));
    }
    if (!methods.length) fail(cls, 'No native functions found in ' + serviceName);
    services.push({ name: serviceName[0].toUpperCase() + serviceName.slice(1), customTags: { serviceName }, platforms: [platform], methods, members: [] });
  }
  if (!services.length) fail(root, 'No services annotated with @RPCServiceRegister("counter") found');
  return services;
}

export function parseNative(files: string[]): ContractModule[] {
  const services = new Map<string, ContractModule>();
  const platforms = new Set<Platform>();
  for (const file of files) {
    const platform = file.endsWith('.swift') ? 'ios' : 'android';
    platforms.add(platform);
    for (const service of parseFile(file, platform)) {
      const name = service.customTags.serviceName!;
      const existing = services.get(name);
      if (!existing) {
        services.set(name, service);
        continue;
      }
      if (existing.platforms.includes(platform)) throw Error(`${file}: Duplicate ${platform} service ${name}`);
      const signature = (m: ContractMethod) => JSON.stringify([m.isAsync, m.parameters, m.returnType]);
      for (const method of existing.methods) {
        const other = service.methods.find(m => m.name === method.name);
        if (!other || signature(method) !== signature(other)) throw Error(`${file}: Native signature mismatch for ${name}.${method.name}`);
        method.platforms = ['ios', 'android'];
      }
      const extra = service.methods.find(m => !existing.methods.some(other => other.name === m.name));
      if (extra) throw Error(`${file}: Native signature mismatch for ${name}.${extra.name}`);
      existing.platforms = ['ios', 'android'];
    }
  }
  for (const [name, service] of services) {
    if (service.platforms.length !== platforms.size) throw Error('Missing platform implementation for ' + name);
  }
  return [...services.values()];
}
