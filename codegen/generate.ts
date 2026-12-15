import { parseNative } from './native.ts';
import { cppSchema, typescriptLayout } from './cpp.ts';
import type { CodegenConfig, ContractModule, ContractMethod, ContractField, ContractType, Documentation, Language, Platform } from './types.ts';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';
import { spawnSync } from 'node:child_process';
import Mustache from 'mustache';
import ts from 'typescript';
import { allPlatforms, readPlatforms, enrichContracts, documentationLines, createManifest as buildManifest } from './metadata.ts';

// Share contract validation between scan and generate so invalid contracts never slip into manifests.
export function createManifest(modules: ContractModule[]) {
  renderContracts(modules, 'dart');
  return buildManifest(modules);
}

const require = createRequire(import.meta.url);
// Pinned ts-gyb parser model extended with NativeRPC Dart, Swift, and Kotlin renderers.
const { parseTypeJSDocTags } = require('ts-gyb/dist/parser/utils.js') as typeof import('ts-gyb/dist/parser/utils.js');
const { ValueParser } = require('ts-gyb/dist/parser/ValueParser.js') as typeof import('ts-gyb/dist/parser/ValueParser.js');
const { ParserLogger } = require('ts-gyb/dist/logger/ParserLogger.js') as typeof import('ts-gyb/dist/logger/ParserLogger.js');

interface DocumentationView { documentation: { text: string }[]; hasDocumentation: boolean }
interface FieldView extends DocumentationView {
  name: string; type: string; optional: boolean; decode: string; encode: string;
  encodeCondition: string; validateRequired: boolean; fieldCondition: string | null; last?: boolean;
  binaryDecode?: string; binaryEncode?: string;
}
interface ModelView extends DocumentationView {
  name: string; enum?: boolean; members?: Array<DocumentationView & { name: string; literal: string; needsSwiftRawValue: boolean }>;
  fields?: FieldView[];
}
interface EventView extends DocumentationView {
  name: string; upperName: string; type: string; decode: string;
  platformGuard: boolean; platform?: Platform; platformEnum: string;
}
interface MethodView extends DocumentationView {
  name: string; params: string | null; hasParams: boolean; resultType: string; isVoid: boolean;
  decode: string; binaryDecode?: string; platformGuard: boolean; platform?: Platform; platformEnum: string;
  sync: boolean; mainActor: boolean; swiftFactory: string; androidDispatcher?: string;
}
interface ServiceView extends DocumentationView { name: string; service: string; methods: MethodView[]; events: EventView[]; hasSync: boolean; hasBackground: boolean }

const directory = path.dirname(fileURLToPath(import.meta.url));
const identifier = /^[A-Za-z][A-Za-z0-9_]*$/;
const validateName = (value: unknown): string => {
  if (typeof value !== 'string' || !identifier.test(value)) throw Error(`Invalid identifier: ${value}`);
  return value;
};
const upper = (value: string) => value[0].toUpperCase() + value.slice(1);

// ts-gyb uses its own TypeScript version. Keep syntax nodes and the checker from the
// same compiler, and use its value parser for DTOs and results only.
function parseServices(files: string[]): ContractModule[] {
  const compiler = createRequire(require.resolve('ts-gyb/dist/parser/ValueParser.js'))('typescript') as typeof ts;
  const program = compiler.createProgram(files, { strict: true, target: compiler.ScriptTarget.ES2020, types: [] });
  const checker = program.getTypeChecker();
  const gybChecker = checker as unknown as ConstructorParameters<typeof ValueParser>[0];
  const parser = new ValueParser(gybChecker, new Set(), new ParserLogger(gybChecker), false);
  const modules: ContractModule[] = [];
  for (const file of program.getRootFileNames()) {
    for (const node of program.getSourceFile(file)!.statements) {
      if (!compiler.isInterfaceDeclaration(node)) continue;
      const symbol = checker.getSymbolAtLocation(node.name);
      const tags = parseTypeJSDocTags(symbol as unknown as Parameters<typeof parseTypeJSDocTags>[0]);
      if (!tags.shouldExport) continue;
      const name = tags.overrideName ?? node.name.text;
      const methods: ContractMethod[] = [];
      for (const method of node.members) {
        if (!compiler.isMethodSignature(method)) throw Error(`Service ${name} must contain methods only`);
        const id = method.name.getText();
        if (methods.some(m => m.name === id)) throw Error(`Duplicate method ${name}.${id}`);
        const args = method.parameters;
        if (args.length > 8 || args.some(p => p.questionToken || p.dotDotDotToken || !p.type)) {
          throw Error(`Expected up to 8 required parameters on ${name}.${id}`);
        }
        const [result, isAsync] = parser.parseFunctionReturnType(method as unknown as Parameters<typeof parser.parseFunctionReturnType>[0]);
        const first = args[0]?.type;
        let parameters: ContractField[] = [];
        let positional = false;
        if (args.length === 1 && first && (compiler.isTypeReferenceNode(first) || compiler.isTypeLiteralNode(first))) {
          const dto = compiler.isTypeLiteralNode(first) ? first : checker.getTypeFromTypeNode(first).getSymbol()?.declarations?.[0];
          if (!dto || !(compiler.isInterfaceDeclaration(dto) || compiler.isTypeLiteralNode(dto)) || !dto.members.length) {
            throw Error(`Expected a nonempty DTO on ${name}.${id}`);
          }
          parameters = dto.members.map(member => {
            const field = parser.fieldFromTypeElement(member as unknown as Parameters<typeof parser.fieldFromTypeElement>[0]);
            if (!field) throw Error(`Invalid DTO field ${member.getText()}`);
            return field as unknown as ContractField;
          });
        } else if (args.length) {
          positional = true;
          parameters = args.map(arg => {
            const value = arg.type!.getText();
            if (!compiler.isIdentifier(arg.name) || (value !== 'number' && value !== 'string' && value !== 'boolean')) {
              throw Error(`Unsupported positional parameter ${arg.getText()} on ${name}.${id}`);
            }
            return { name: validateName(arg.name.text), type: { kind: 'basicType', value } };
          });
        }
        methods.push({ name: id, parameters, positional, returnType: result as ContractType | null, isAsync, platforms: allPlatforms });
      }
      modules.push({ name, members: [], methods, customTags: tags.customTags, platforms: allPlatforms });
    }
  }
  return modules;
}

export function parseContracts(files: string[]): ContractModule[] {
  if (files.some(file => /\.(kt|swift)$/.test(file))) {
    if (files.some(file => !/\.(kt|swift)$/.test(file))) throw Error('Use separate configurations for TypeScript and native sources');
    return parseNative(files);
  }
  const program = ts.createProgram(files, { strict: true, target: ts.ScriptTarget.ES2020, noEmit: true, types: [] });
  const methodDeclarations = new Map<string, Map<string, { platforms: Platform[]; paramsName: string | null | undefined; iosExecution?: 'main' | 'background'; androidExecution?: 'main' | 'background' }>>();
  const platforms = readPlatforms;
  const declarations = new Map<string, ts.InterfaceDeclaration>();
  const execution = (node: ts.Node, supported: Platform[], platform: Platform, fallback?: 'main' | 'background') => {
    const tagName = `${platform}Execution`;
    const tags = ts.getJSDocTags(node).filter(tag => tag.tagName.text === tagName);
    const value = tags.length ? (ts.getTextOfJSDocComment(tags[0].comment) ?? '').trim() : fallback;
    if (tags.length > 1 || (value !== undefined && !['main', 'background'].includes(value)) || (tags.length && !supported.includes(platform))) {
      throw Error(`Invalid @${tagName} on ${node.getText()}`);
    }
    return supported.includes(platform) ? value as 'main' | 'background' | undefined : undefined;
  };

  const diagnostics = ts.getPreEmitDiagnostics(program);
  if (diagnostics.length) throw Error(ts.formatDiagnosticsWithColorAndContext(diagnostics, {
    getCanonicalFileName: f => f, getCurrentDirectory: () => directory, getNewLine: () => '\n',
  }));
  // Accept only cross-language expressible contracts; fail fast on unsupported TS constructs.
  for (const sourceFile of program.getSourceFiles().filter(file => !file.isDeclarationFile)) {
    const file = sourceFile.fileName;
    const visit = (node: ts.Node) => {
      if (ts.getJSDocTags(node).some(tag => ['iosExecution', 'androidExecution'].includes(tag.tagName.text)) &&
          !(ts.isMethodSignature(node) || (ts.isInterfaceDeclaration(node) && ts.getJSDocTags(node).some(tag => tag.tagName.text === 'shouldExport')))) {
        throw Error('Execution tags are only valid on services and RPC methods');
      }
      if (ts.isInterfaceDeclaration(node) && ts.getJSDocTags(node).some(tag => tag.tagName.text === 'shouldExport')) {
        const supported = platforms(node);
        const defaultExecution = execution(node, supported, 'ios', 'main');
        const defaultAndroidExecution = execution(node, supported, 'android');
        const events = ts.getJSDocTags(node).some(tag => tag.tagName.text === 'rpcKind' && ts.getTextOfJSDocComment(tag.comment)?.trim() === 'events');
        if (events && [node, ...node.members].some(member => ts.getJSDocTags(member).some(tag => ['iosExecution', 'androidExecution'].includes(tag.tagName.text)))) {
          throw Error('Execution tags are not valid on events');
        }
        if (!events) {
          for (const method of node.members.filter(ts.isMethodSignature)) {
            if (method.type && !(ts.isTypeReferenceNode(method.type) && method.type.typeName.getText() === 'Promise') &&
                [node, method].some(item => ts.getJSDocTags(item).some(tag => ['iosExecution', 'androidExecution'].includes(tag.tagName.text)))) {
              throw Error(`Synchronous method ${method.name.getText()} cannot specify a thread hop`);
            }
          }
        }
        const symbol = program.getTypeChecker().getSymbolAtLocation(node.name);
        const { overrideName } = parseTypeJSDocTags(symbol as unknown as Parameters<typeof parseTypeJSDocTags>[0]);
        declarations.set(overrideName ?? node.name.text, node);
        methodDeclarations.set(overrideName ?? node.name.text, new Map(node.members.filter(ts.isMethodSignature)
          .map(method => [method.name.getText(), {
            platforms: platforms(method, supported),
            iosExecution: events ? undefined : execution(method, platforms(method, supported), 'ios', defaultExecution),
            androidExecution: events ? undefined : execution(method, platforms(method, supported), 'android', defaultAndroidExecution),
            paramsName: method.parameters[0]?.type && ts.isTypeReferenceNode(method.parameters[0].type)
              ? method.parameters[0].type.typeName.getText() : null,
          }])));
      }
      if (node.kind === ts.SyntaxKind.AnyKeyword || node.kind === ts.SyntaxKind.UnknownKeyword ||
          ts.isIndexSignatureDeclaration(node) || ts.isTypeAliasDeclaration(node) || ts.isHeritageClause(node) ||
          ts.isFunctionTypeNode(node) || ts.isCallSignatureDeclaration(node) || ('typeParameters' in node && (node.typeParameters as ts.NodeArray<ts.TypeParameterDeclaration> | undefined)?.length) ||
          (ts.isMethodSignature(node) && (ts.isTypeLiteralNode(node.parent) ||
            (ts.isInterfaceDeclaration(node.parent) && !ts.getJSDocTags(node.parent).some(tag => tag.tagName.text === 'shouldExport'))))) {
        throw Error(`Unsupported contract syntax in ${file}: ${node.getText()}`);
      }
      if (ts.isUnionTypeNode(node) && node.types.filter(t => t.kind !== ts.SyntaxKind.UndefinedKeyword && t.getText() !== 'null').length !== 1) {
        throw Error(`Unsupported union: ${node.getText()}`);
      }
      ts.forEachChild(node, visit);
    };
    visit(sourceFile);
  }
  const modules = parseServices(files);
  if (!modules.length) throw Error('No @shouldExport service interfaces found');
  for (const module of modules) {
    for (const method of module.methods) {
      const declaration = methodDeclarations.get(module.name)?.get(method.name);
      method.platforms = declaration?.platforms ?? ['ios', 'android'];
      method.paramsName = declaration?.paramsName;
      method.iosExecution = declaration?.iosExecution;
      method.androidExecution = declaration?.androidExecution;
    }
  }
  enrichContracts(modules, program, declarations);
  return modules;
}

export function renderContracts(modules: ContractModule[], language: Language, kotlinPackage = 'com.nativerpc.generated', options: { cppLayouts?: boolean; platform?: Platform; swiftAccess?: 'internal' | 'public'; binaryCodec?: boolean } = {}): string {
  if (language === 'cpp') {
    const template = fs.readFileSync(path.join(directory, 'templates/cpp.mustache'), 'utf8');
    return Mustache.render(template, cppSchema(modules, options.platform ?? 'ios'));
  }
  const binaryCodec = (options.binaryCodec ?? true) && language !== 'typescript';
  const models = new Map<string, ModelView>();
  let hasPlatformFields = false;
  const docs = (metadata?: Documentation, platforms?: Platform[]) => {
    const documentation = documentationLines(metadata);
    if (platforms?.length === 1) documentation.push({ text: `Platforms: ${platforms[0]}` });
    return { documentation, hasDocumentation: documentation.length > 0 };
  };
  const includesPlatform = (field: ContractField) => (language === 'dart' || language === 'typescript') || (field.platforms ?? allPlatforms).includes(language === 'swift' ? 'ios' : 'android');
  const conditional = (field: ContractField) => language === 'dart' && (field.platforms ?? allPlatforms).length === 1;
  const condition = (field: ContractField) => `_nativeRPCSupportsPlatform(TargetPlatform.${field.platforms![0] === 'ios' ? 'iOS' : 'android'})`;
  const scalarLanguage = language;
  const primitives = {
    typescript: { string: 'string', number: 'number', boolean: 'boolean' },
    dart: { string: 'String', number: 'double', boolean: 'bool' },
    swift: { string: 'String', number: 'Double', boolean: 'Bool' },
    kotlin: { string: 'String', number: 'Double', boolean: 'Boolean' },
  };
  function type(value: ContractType | null): string {
    if (value == null) return (language === 'dart' || language === 'typescript') ? 'void' : language === 'swift' ? 'Void' : 'Unit';
    switch (value.kind) {
      case 'basicType': return language === 'dart' && value.wire ? 'int' : primitives[scalarLanguage][value.value];
      case 'optionalType': return language === 'typescript' ? `${type(value.wrappedType)} | null` : `${type(value.wrappedType)}?`;
      case 'arrayType': {
        const item = type(value.elementType);
        return language === 'typescript' ? `Array<${item}>` : language === 'swift' ? `[${item}]` : `List<${item}>`;
      }
      case 'interfaceType':
        registerModel(validateName(value.name), value.members, value.documentationMetadata);
        return validateName(value.name);
      case 'enumType': {
        validateName(value.name);
        if (value.subType !== 'string') throw Error('Only string enums are supported; numeric widths must be explicitly designed');
        if (!models.has(value.name)) {
          models.set(value.name, { name: value.name, ...docs(value.documentationMetadata), enum: true, members: value.members.map(m => ({
            name: validateName(m.key), ...docs(m.documentationMetadata), literal: JSON.stringify(m.value),
            needsSwiftRawValue: m.key !== m.value,
          })) });
        }
        return value.name;
      }
      default: throw Error(`Unsupported type: ${value.kind}`);
    }
  }
  function decode(value: ContractType | null, expression: string): string {
    if (value == null) return '';
    if (value.kind === 'optionalType') return `${expression} == null ? null : ${decode(value.wrappedType, expression)}`;
    if (value.kind === 'basicType' && value.value === 'number' && !value.wire) return `nativeRPCValue<num>(${expression}).toDouble()`;
    if (value.kind === 'interfaceType') return `${type(value)}.fromJson(nativeRPCObject(${expression}))`;
    if (value.kind === 'enumType') return `${type(value)}.fromValue(nativeRPCValue<String>(${expression}))`;
    if (value.kind === 'arrayType') return `nativeRPCValue<List<Object?>>(${expression}).map((item) => ${decode(value.elementType, 'item')}).toList()`;
    return `nativeRPCValue<${type(value)}>(${expression})`;
  }
  function encode(value: ContractType, expression: string): string {
    if (value.kind === 'optionalType' && value.wrappedType.kind === 'basicType') return expression;
    if (value.kind === 'optionalType') return `${expression} == null ? null : ${encode(value.wrappedType, `${expression}!`)}`;
    if (value.kind === 'interfaceType') return `${expression}.toJson()`;
    if (value.kind === 'enumType') return `${expression}.value`;
    if (value.kind === 'arrayType') return `${expression}.map((item) => ${encode(value.elementType, 'item')}).toList()`;
    return expression;
  }
  function binaryDecodeDart(value: ContractType | null, readerExpr = 'reader'): string {
    if (value == null) return '';
    if (value.kind === 'optionalType') return `${readerExpr}.readOptional((r) => ${binaryDecodeDart(value.wrappedType, 'r')})`;
    if (value.kind === 'basicType') {
      if (value.wire) return `${readerExpr}.read${upper(value.wire)}()`;
      if (value.value === 'number') return `${readerExpr}.readDouble()`;
      if (value.value === 'boolean') return `${readerExpr}.readBool()`;
      return `${readerExpr}.readString()`;
    }
    if (value.kind === 'interfaceType') return `${type(value)}.fromBinary(${readerExpr})`;
    if (value.kind === 'enumType') return `${type(value)}.fromValue(${readerExpr}.readString())`;
    if (value.kind === 'arrayType') {
      if (value.elementType.kind === 'basicType' && value.elementType.value === 'number') {
        return `${readerExpr}.readDoubleList()`;
      }
      return `${readerExpr}.readList((r) => ${binaryDecodeDart(value.elementType, 'r')})`;
    }
    throw Error(`Unsupported binary type: ${value.kind}`);
  }
  function binaryEncodeDart(value: ContractType, expr: string, writerExpr = 'writer'): string {
    if (value.kind === 'optionalType') {
      return `${writerExpr}.writeOptional(${expr}, (v, w) => ${binaryEncodeDart(value.wrappedType, 'v', 'w')})`;
    }
    if (value.kind === 'basicType') {
      if (value.wire) return `${writerExpr}.write${upper(value.wire)}(${expr})`;
      if (value.value === 'number') return `${writerExpr}.writeDouble(${expr})`;
      if (value.value === 'boolean') return `${writerExpr}.writeBool(${expr})`;
      return `${writerExpr}.writeString(${expr})`;
    }
    if (value.kind === 'interfaceType') return `${expr}.encodeBinary(${writerExpr})`;
    if (value.kind === 'enumType') return `${writerExpr}.writeString(${expr}.value)`;
    if (value.kind === 'arrayType') {
      if (value.elementType.kind === 'basicType' && value.elementType.value === 'number') {
        return `${writerExpr}.writeDoubleList(${expr})`;
      }
      return `${writerExpr}.writeList(${expr}, (v, w) => ${binaryEncodeDart(value.elementType, 'v', 'w')})`;
    }
    throw Error(`Unsupported binary type: ${value.kind}`);
  }
  function kotlinCodec(value: ContractType | null): string {
    const codec = 'NativeRPCBinaryCodec';
    if (!value) return `${codec}.UNIT`;
    switch (value.kind) {
      case 'basicType': return `${codec}.${{ string: 'STRING', number: 'DOUBLE', boolean: 'BOOLEAN' }[value.value]}`;
      case 'enumType':
      case 'interfaceType': return `${type(value)}.BINARY_CODEC`;
      case 'optionalType': return `${codec}.nullable(${kotlinCodec(value.wrappedType)})`;
      case 'arrayType': return value.elementType.kind === 'basicType' && value.elementType.value === 'number'
        ? `${codec}.DOUBLE_LIST` : `${codec}.listOf(${kotlinCodec(value.elementType)})`;
      default: throw Error(`Unsupported binary type: ${value.kind}`);
    }
  }
  function binaryDecodeSwift(value: ContractType): string {
    if (value.kind === 'optionalType') {
      return `try Optional<${type(value.wrappedType)}>(fromBinary: &reader)`;
    }
    return `try ${type(value)}(fromBinary: &reader)`;
  }
  function binaryEncodeSwift(expr: string): string {
    return `${expr}.encodeBinary(to: writer)`;
  }
  function registerModel(name: string, members: ContractField[], metadata?: Documentation) {
    validateName(name);
    if (models.has(name)) return;
    const model: ModelView = { name, ...docs(metadata), fields: [] };
    models.set(name, model);
    model.fields = members.filter(includesPlatform).map(field => {
      const platformField = conditional(field);
      hasPlatformFields ||= platformField;
      const optional = field.type.kind === 'optionalType';
      const dartOptional = optional || platformField;
      const fieldType: ContractType = platformField && !optional ? { kind: 'optionalType', wrappedType: field.type } : field.type;
      const fieldCondition = platformField ? condition(field) : null;
      const rawDecode = decode(field.type, `json['${field.name}']`);
      const fieldName = validateName(field.name);
      const rawBinDecode = binaryCodec && language !== 'kotlin'
        ? (language === 'dart' ? binaryDecodeDart(field.type) : binaryDecodeSwift(field.type))
        : undefined;
      const rawBinEncode = binaryCodec && language !== 'kotlin'
        ? (language === 'dart'
            ? binaryEncodeDart(field.type, platformField && !optional ? `${fieldName}!` : fieldName)
            : binaryEncodeSwift(fieldName))
        : undefined;
      return {
        name: fieldName, ...docs(field.documentationMetadata, field.platforms), type: type(fieldType),
        optional: language === 'typescript' ? optional || field.platforms?.length === 1 : language === 'dart' ? dartOptional : optional,
        decode: platformField ? `${fieldCondition} ? ${rawDecode} : null` : rawDecode,
        encode: fieldType.kind === 'optionalType' && fieldType.wrappedType.kind !== 'basicType'
          ? encode(fieldType.wrappedType, `${field.name}!`) : encode(fieldType, field.name),
        encodeCondition: [fieldCondition, dartOptional ? `${field.name} != null` : null].filter(Boolean).join(' && '),
        validateRequired: platformField && !optional,
        fieldCondition,
        binaryDecode: rawBinDecode ? (platformField ? `${fieldCondition} ? ${rawBinDecode} : null` : rawBinDecode) : undefined,
        binaryEncode: rawBinEncode,
        fieldCodec: binaryCodec && language === 'kotlin' ? kotlinCodec(field.type) : undefined,
      };
    });
    model.fields.forEach((field, index) => { field.last = index === model.fields!.length - 1; });
    if (!members.length) throw Error(`Empty object ${name} is unsupported`);
  }

  const services: ServiceView[] = [];
  const eventModules: ContractModule[] = [];
  const names = new Set();
  const supports = (method: ContractMethod) => (language === 'dart' || language === 'typescript') || (method.platforms ?? ['ios', 'android']).includes(language === 'swift' ? 'ios' : 'android');
  for (const module of modules) {
    if (module.members.length) throw Error(`Service ${module.name} must contain methods only`);
    const service = module.customTags.serviceName;
    validateName(service);
    if (module.customTags.rpcKind === 'events') { eventModules.push(module); continue; }
    if (names.has(service)) throw Error(`Duplicate service ${service}`);
    names.add(service);
    const methods = module.methods.filter(supports).map(method => {
      validateName(method.name);
      if (['arrayType', 'enumType'].includes(method.returnType?.kind ?? '')) throw Error('Direct array/enum results are unsupported by the current Android DSL; wrap in a DTO');
      if (method.returnType?.kind === 'optionalType') throw Error('Nullable method results are unsupported by the current Android DSL');

      const params = !method.positional && method.parameters.length ? method.paramsName ?? `${module.name}${upper(method.name)}Params` : null;
      if (params) registerModel(params, method.parameters, method.paramsDocumentation);
      const resultType = type(method.returnType);
      const positional = (method.positional ? method.parameters : []).map(field => {
        // A positional argument can be renamed locally without changing its wire representation.
        let name = validateName(field.name);
        if (['bytes', 'ffi', 'result', 'implementation', 'backgroundImplementation'].includes(name)) {
          do { name += '_'; } while (method.parameters.some(other => other.name === name));
        }
        return { ...field, name };
      });
      const args = positional.map(field => field.name).join(', ');
      const signature = positional.map(({ name, type: value }) => language === 'dart'
        ? type(value) + ' ' + name : name + ': ' + type(value)).join(', ');
      const binaryArgs = language === 'dart' && binaryCodec && positional.length
        ? '(NativeRPCBinaryWriter()' + positional.map(field => binaryEncodeDart(field.type, field.name, '.')).join('') + ').toBytes()'
        : undefined;
      return {
        positional: method.positional, signature, args, binaryArgs,
        positionalResultCodec: language === 'kotlin' && binaryCodec && method.positional && method.returnType?.kind === 'interfaceType'
          ? kotlinCodec(method.returnType) : undefined,
        swiftArgs: positional.map(field => '_ ' + field.name + ': ' + type(field.type)).join(', '),
        layout: options.cppLayouts ? typescriptLayout(method) : undefined,
        sync: !method.isAsync, name: method.name, ...docs(method.documentationMetadata, method.platforms), params, hasParams: !!params, resultType, isVoid: !method.returnType,
        decode: decode(method.returnType, 'result'),
        binaryDecode: binaryCodec && language === 'dart' ? binaryDecodeDart(method.returnType, 'NativeRPCBinaryReader(bytes)') : undefined,
        resultCodec: binaryCodec && language === 'kotlin' ? kotlinCodec(method.returnType) : undefined,
        androidDispatcher: method.androidExecution === 'main' ? 'Main.immediate' : method.androidExecution === 'background' ? 'Default' : undefined,
        mainActor: method.iosExecution !== 'background', swiftFactory: method.iosExecution === 'background' ? 'BackgroundAsyncFunction' : 'AsyncFunction',
        platformGuard: (language === 'dart' || language === 'typescript') && method.platforms?.length === 1,
        platform: method.platforms?.[0], platformEnum: method.platforms?.[0] === 'ios' ? 'iOS' : 'android',
      };
    });
    services.push({ name: validateName(module.name), ...docs(module.documentationMetadata, module.platforms), service: validateName(service), methods, events: [], hasSync: methods.some(method => method.sync), hasBackground: methods.some(method => !method.mainActor) });
  }
  for (const module of eventModules) {
    const service = services.find(s => s.service === module.customTags.serviceName);
    if (!service) throw Error(`Events have no matching service: ${module.name}`);
    for (const event of module.methods) {
      if (event.parameters.length || event.isAsync || !event.returnType) throw Error('Event must be a no-arg method returning payload type');
      validateName(event.name);
      if (!supports(event)) continue;
      service.events.push({ name: event.name, ...docs(event.documentationMetadata, event.platforms), upperName: upper(event.name), type: type(event.returnType), decode: decode(event.returnType, 'event'),
        platformGuard: (language === 'dart' || language === 'typescript') && event.platforms?.length === 1, platform: event.platforms?.[0], platformEnum: event.platforms?.[0] === 'ios' ? 'iOS' : 'android' });
    }
  }
  const template = fs.readFileSync(path.join(directory, 'templates', `${language}.mustache`), 'utf8');
  const activeServices = services.filter(service => service.methods.length || service.events.length);
  const rendered = Mustache.render(template, { models: [...models.values()], services: activeServices, kotlinPackage,
    cppLayouts: options.cppLayouts, hasPlatformFields, publicSwift: options.swiftAccess === 'public', access: options.swiftAccess === 'public' ? 'public ' : '',
    binaryCodec, hasBinaryModels: binaryCodec && [...models.values()].some(model => !model.enum),
    hasAndroidExecution: activeServices.some(service => service.methods.some(method => method.androidDispatcher)),
    hasPlatformGuards: hasPlatformFields || activeServices.some(service => [...service.methods, ...service.events].some(method => method.platformGuard)),
  }).replace(/[ \t]+$/gm, '');
  return rendered;
}

export function generate(configPath: string, check = false, options: { formatDart?: boolean } = {}) {
  const config = JSON.parse(fs.readFileSync(configPath, 'utf8')) as CodegenConfig;
  if (config.formatDart !== undefined && typeof config.formatDart !== 'boolean') throw Error('formatDart must be a boolean');
  const formatDart = options.formatDart ?? config.formatDart ?? false;
  const base = path.dirname(configPath);
  const files = config.source.map(f => path.resolve(base, f));
  const modules = parseContracts(files);
  if (files.some(file => /\.(kt|swift)$/.test(file)) && (config.targets.swift || config.targets.kotlin)) {
    throw Error('Native sources generate client targets only');
  }
  const serviceNames = new Set(modules.filter(module => module.customTags.rpcKind !== 'events').map(module => module.customTags.serviceName));
  const outputs = Object.entries(config.targets).flatMap(([language, configured]) => {
    if (!['dart', 'swift', 'kotlin', 'typescript', 'cpp'].includes(language)) throw Error(`Unsupported target: ${language}`);
    const targets = typeof configured === 'string' ? [{ path: configured }] : Array.isArray(configured) ? configured : [configured];
    return targets.map(target => {
      if (!target || typeof target.path !== 'string' || !target.path.trim()) throw Error('Target requires a nonempty path');
      if (target.services && (!Array.isArray(target.services) || !target.services.length ||
          new Set(target.services).size !== target.services.length || target.services.some(name => !serviceNames.has(name)))) {
        throw Error(`Invalid target services: ${JSON.stringify(target.services)}`);
      }
      if (target.swiftAccess !== undefined && (language !== 'swift' || !['internal', 'public'].includes(target.swiftAccess))) throw Error('Invalid swiftAccess target');
      if (target.platform !== undefined && (language !== 'cpp' || !allPlatforms.includes(target.platform))) throw Error('Invalid cpp platform');
      const selected = target.services ? modules.filter(module => target.services!.includes(module.customTags.serviceName ?? '')) : modules;
      const content = renderContracts(selected, language as Language, target.kotlinPackage ?? config.kotlinPackage, {
        cppLayouts: language === 'typescript' && !!config.targets.cpp,
        platform: target.platform,
        swiftAccess: target.swiftAccess,
        binaryCodec: target.binaryCodec ?? config.binaryCodec,
      });
      return { language, file: path.resolve(base, target.path), content };
    });
  });
  const manifest = { language: 'manifest', file: path.resolve(base, config.manifest ?? 'build/native-rpc.manifest.json'),
    content: `${JSON.stringify(createManifest(modules), null, 2)}\n` };
  if (outputs.some(output => output.file === manifest.file)) throw Error('Duplicate output paths');
  if ([...outputs, manifest].some(output => files.includes(output.file))) throw Error('Output would overwrite input');
  if (!check) outputs.push(manifest);
  if (new Set(outputs.map(output => output.file)).size !== outputs.length) throw Error('Duplicate output paths');
  for (const output of outputs) {
    if (output.language !== 'dart' || !formatDart) continue;
    const format = spawnSync(process.env.DART ?? 'dart', [
      'format', '--page-width', '150', '--output', 'show', '--summary', 'none', '--stdin-name', output.file,
    ], { input: output.content, encoding: 'utf8' });
    if (format.status !== 0) throw Error(`Dart formatting was requested but dart format failed: ${format.stderr || format.error}`);
    output.content = format.stdout;
  }
  for (const output of outputs) {
    if (check) {
      if (!fs.existsSync(output.file) || fs.readFileSync(output.file, 'utf8') !== output.content) throw Error(`Generated drift: ${output.file}`);
    } else {
      fs.mkdirSync(path.dirname(output.file), { recursive: true });
      fs.writeFileSync(output.file, output.content);
    }
  }
  console.log(`${check ? 'Checked' : 'Generated'} ${outputs.length} NativeRPC targets`);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const configFlag = process.argv.indexOf('--config');
  generate(configFlag < 0 ? path.resolve('native-rpc/config.json') : path.resolve(process.argv[configFlag + 1]), process.argv.includes('--check'), { formatDart: process.argv.includes('--format-dart') ? true : undefined });
}
