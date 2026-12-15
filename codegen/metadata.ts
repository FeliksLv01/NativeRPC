import type { ContractModule, ContractField, ContractType, Documentation, DocumentedNode, Manifest, Platform, Schema, TypeDefinition } from './types.ts';
import ts from 'typescript';

export const allPlatforms: Platform[] = ['ios', 'android'];

export function readPlatforms(node: DocumentedNode, inherited: Platform[] = allPlatforms): Platform[] {
  const tags = ts.getJSDocTags(node).filter(tag => tag.tagName.text === 'platforms');
  if (!tags.length) return [...inherited];
  const value = ts.getTextOfJSDocComment(tags[0].comment) ?? '';
  const names = value.trim().split(/[\s,]+/).filter(Boolean);
  if (tags.length !== 1 || !names.length || new Set(names).size !== names.length ||
      names.some(name => !allPlatforms.includes(name as Platform) || !inherited.includes(name as Platform))) {
    throw Error(`Invalid @platforms on ${node.name?.getText()}: use ios, android or ios android within the service platforms`);
  }
  return names as Platform[];
}

export function readDocumentation(node: DocumentedNode, checker: ts.TypeChecker): Documentation {
  const symbol = node.name && checker.getSymbolAtLocation(node.name);
  const description = symbol ? ts.displayPartsToString(symbol.getDocumentationComment(checker)) :
    (node.jsDoc ?? []).map(doc => ts.getTextOfJSDocComment(doc.comment) ?? '').filter(Boolean).join('\n');
  const tags = ts.getJSDocTags(node);
  const examples = tags.filter(tag => tag.tagName.text === 'example').map(tag => {
    const text = ts.getTextOfJSDocComment(tag.comment) ?? '';
    try { return JSON.parse(text); } catch { throw Error(`Invalid @example JSON on ${node.name?.getText()}: ${text}`); }
  });
  const deprecated = tags.find(tag => tag.tagName.text === 'deprecated');
  const internal = tags.filter(tag => tag.tagName.text === 'internal');
  if (internal.length > 1 || internal.some(tag => (ts.getTextOfJSDocComment(tag.comment) ?? '').trim())) {
    throw Error(`Invalid @internal on ${node.name?.getText()}: use one marker without arguments`);
  }
  const minVersion: Partial<Record<Platform, string>> = {};
  for (const tag of tags.filter(tag => tag.tagName.text === 'minVersion')) {
    const text = (ts.getTextOfJSDocComment(tag.comment) ?? '').trim();
    const match = /^(ios|android) ((?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*))$/.exec(text);
    if (!match || minVersion[match[1] as Platform] || match[2].split('.').some(part => !Number.isSafeInteger(Number(part)))) {
      throw Error(`Invalid @minVersion on ${node.name?.getText()}: ${text}`);
    }
    minVersion[match[1] as Platform] = match[2];
  }
  if ((internal.length || Object.keys(minVersion).length) &&
      !(ts.isPropertySignature(node) || ts.isMethodSignature(node) ||
        (ts.isInterfaceDeclaration(node) && tags.some(tag => tag.tagName.text === 'shouldExport')))) {
    throw Error(`Catalog metadata is only supported on services, methods, events and fields: ${node.name?.getText()}`);
  }
  return { ...(description ? { description } : {}), ...(examples.length ? { examples } : {}),
    ...(internal.length ? { internal: true } : {}), ...(Object.keys(minVersion).length ? { minVersion } : {}),
    ...(deprecated ? { deprecated: ts.getTextOfJSDocComment(deprecated.comment) ?? '' } : {}) };
}

// 补充 ts-gyb 未保留的字段标签；通过 checker 解析引用，支持配置 source 引用的其他契约文件。
export function enrichContracts(modules: ContractModule[], program: ts.Program, declarations: Map<string, ts.InterfaceDeclaration>) {
  const checker = program.getTypeChecker();
  const seen = new WeakSet();
  function enrichType(value: ContractType | null, node?: ts.TypeNode) {
    if (!value || !node || seen.has(value)) return;
    seen.add(value);
    if (value.kind === 'optionalType') {
      const inner = ts.isUnionTypeNode(node) ? node.types.find(t => t.kind !== ts.SyntaxKind.UndefinedKeyword && t.getText() !== 'null') : node;
      enrichType(value.wrappedType, inner);
    } else if (value.kind === 'arrayType') {
      enrichType(value.elementType, ts.isArrayTypeNode(node) ? node.elementType : (ts.isTypeReferenceNode(node) ? node.typeArguments?.[0] : undefined));
    } else if (value.kind === 'interfaceType' || value.kind === 'enumType') {
      let declaration = checker.getTypeFromTypeNode(node).getSymbol()?.declarations?.[0];
      if (declaration && ts.isEnumMember(declaration)) declaration = declaration.parent;
      if (!declaration) throw Error(`Cannot resolve contract type: ${node.getText()}`);
      value.documentationMetadata = readDocumentation(declaration, checker);
      value.platforms = readPlatforms(declaration);
      if (value.kind === 'interfaceType') enrichFields(value.members, declaration, value.platforms);
      else {
        if (!ts.isEnumDeclaration(declaration)) throw Error(`Cannot resolve enum: ${node.getText()}`);
        for (const member of value.members) {
          const source = declaration.members.find(m => m.name.getText() === member.key);
          if (!source) throw Error(`Cannot resolve enum member: ${member.key}`);
          member.documentationMetadata = readDocumentation(source, checker);
          for (const example of member.documentationMetadata.examples ?? []) {
            if (example !== member.value) throw Error(`Invalid @example type on ${value.name}.${member.key}`);
          }
        }
      }
      validateExamples(value.documentationMetadata, value, value.name!);
    }
  }
  function enrichFields(fields: ContractField[], node: ts.Node, inherited: Platform[]) {
    if (!ts.isInterfaceDeclaration(node) && !ts.isTypeLiteralNode(node)) throw Error(`Cannot resolve fields: ${node.getText()}`);
    for (const field of fields) {
      const source = node.members.filter(ts.isPropertySignature).find(member => member.name?.getText() === field.name);
      if (!source) throw Error(`Cannot resolve field: ${field.name}`);
      field.platforms = readPlatforms(source, inherited);
      field.documentationMetadata = readDocumentation(source, checker);
      validateCatalogMetadata(field.documentationMetadata, field.platforms, field.name);
      enrichType(field.type, source.type);
      validateExamples(field.documentationMetadata, field.type, field.name, field.platforms);
    }
  }
  for (const module of modules) {
    const declaration = declarations.get(module.name);
    if (!declaration) throw Error(`Cannot resolve service: ${module.name}`);
    module.documentationMetadata = readDocumentation(declaration, checker);
    module.platforms = readPlatforms(declaration);
    validateCatalogMetadata(module.documentationMetadata, module.platforms, module.name);
    for (const method of module.methods) {
      const source = declaration.members.filter(ts.isMethodSignature).find(member => member.name.getText() === method.name);
      if (!source) throw Error(`Cannot resolve method: ${module.name}.${method.name}`);
      method.documentationMetadata = readDocumentation(source, checker);
      method.platforms = readPlatforms(source, module.platforms);
      inheritCatalogMetadata(module.documentationMetadata, method.documentationMetadata, method.platforms, `${module.name}.${method.name}`);
      const parameterNode = source.parameters[0]?.type;
      if (parameterNode && !method.positional) {
        const parameterType = checker.getTypeFromTypeNode(parameterNode);
        const dto = parameterType.getSymbol()?.declarations?.[0] ?? parameterNode;
        method.paramsDocumentation = ts.isInterfaceDeclaration(dto) ? readDocumentation(dto, checker) : {};
        enrichFields(method.parameters, dto, readPlatforms(dto));
        validateExamples(method.paramsDocumentation, { kind: 'interfaceType', members: method.parameters }, method.paramsName ?? method.name, method.platforms);
      }
      let resultNode = source.type;
      if (method.isAsync) resultNode = resultNode && ts.isTypeReferenceNode(resultNode) ? resultNode.typeArguments?.[0] : undefined;
      enrichType(method.returnType, resultNode);
      if (method.positional) {
        for (const example of method.documentationMetadata.examples ?? []) {
          if (!Array.isArray(example) || example.length !== method.parameters.length ||
              !method.parameters.every((param, i) => method.platforms.every(platform => matches(example[i], param.type, platform)))) {
            throw Error(`Invalid @example type on ${module.name}.${method.name}`);
          }
        }
        continue;
      }
      validateExamples(method.documentationMetadata, method.parameters.length ? { kind: 'interfaceType', members: method.parameters } : method.returnType,
        `${module.name}.${method.name}`, method.platforms);
    }
  }
}

function compareVersions(left: string, right: string) {
  const a = left.split('.').map(Number);
  const b = right.split('.').map(Number);
  for (let i = 0; i < 3; i++) if (a[i] !== b[i]) return a[i] < b[i] ? -1 : 1;
  return 0;
}

function validateCatalogMetadata(metadata: Documentation = {}, platforms: Platform[], name: string) {
  if (Object.keys(metadata.minVersion ?? {}).some(platform => !platforms.includes(platform as Platform))) {
    throw Error(`Invalid @minVersion platform on ${name}`);
  }
}

// Only catalog projection inherits versions/internal; renderers continue using documentationLines.
function inheritCatalogMetadata(parent: Documentation = {}, own: Documentation = {}, platforms: Platform[], name: string): Documentation {
  validateCatalogMetadata(own, platforms, name);
  const minVersion: Partial<Record<Platform, string>> = {};
  for (const platform of platforms) {
    const inherited = parent.minVersion?.[platform];
    const declared = own.minVersion?.[platform];
    if (inherited && declared && compareVersions(declared, inherited) < 0) {
      throw Error(`@minVersion cannot precede its service on ${name}: ${platform}`);
    }
    if (declared || inherited) minVersion[platform] = declared ?? inherited;
  }
  return { ...own, ...(parent.internal || own.internal ? { internal: true } : {}),
    ...(Object.keys(minVersion).length ? { minVersion } : {}) };
}

function matches(value: unknown, type: ContractType | null, platform: Platform): boolean {
  if (!type) return value === null;
  switch (type.kind) {
    case 'optionalType': return value === null || value === undefined || matches(value, type.wrappedType, platform);
    case 'basicType': return typeof value === type.value && (type.value !== 'number' || Number.isFinite(value));
    case 'arrayType': return Array.isArray(value) && value.every(item => matches(item, type.elementType, platform));
    case 'enumType': return type.members.some(member => member.value === value);
    case 'interfaceType': {
      if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
      if (Object.keys(value).some(key => !type.members.some(field => field.name === key))) return false;
      return type.members.every(field => {
        if (!(field.platforms ?? allPlatforms).includes(platform)) return !(field.name in value) || matches((value as Record<string, unknown>)[field.name], field.type, platform);
        return matches((value as Record<string, unknown>)[field.name], field.type, platform);
      });
    }
    default: return false;
  }
}

function validateExamples(documentation: Documentation, type: ContractType | null, name: string, platforms: Platform[] = allPlatforms) {
  for (const example of documentation.examples ?? []) {
    if (!platforms.every(platform => matches(example, type, platform))) throw Error(`Invalid @example type on ${name}`);
  }
}

export function documentationLines(metadata: Documentation = {}) {
  const lines = (metadata.description ?? '').split('\n').filter(Boolean);
  for (const example of metadata.examples ?? []) lines.push(`Example: ${JSON.stringify(example)}`);
  if ('deprecated' in metadata) lines.push(`Deprecated: ${metadata.deprecated}`);
  return lines.map(text => ({ text: text.replaceAll('*/', '* /') }));
}

export function createManifest(modules: ContractModule[]): Manifest {
  const types: Record<string, TypeDefinition> = Object.create(null);
  function model(name: string, members: ContractField[], documentation: Documentation = {}): Schema {
    if (!types[name]) {
      types[name] = { kind: 'object', ...documentation, fields: [] };
      types[name].fields = members.map(field => ({ name: field.name, required: field.type.kind !== 'optionalType',
        platforms: field.platforms ?? allPlatforms, ...field.documentationMetadata, type: schema(field.type) }));
    }
    return { $ref: `#/types/${name}` };
  }
  function schema(value: ContractType | null): Schema {
    if (!value) return { kind: 'void' };
    switch (value.kind) {
      case 'basicType': return { kind: value.value, ...(value.wire && { wire: value.wire }) };
      case 'optionalType': return { ...schema(value.wrappedType), nullable: true };
      case 'arrayType': return { kind: 'array', items: schema(value.elementType) };
      case 'interfaceType': return model(value.name!, value.members, value.documentationMetadata);
      case 'enumType':
        types[value.name] ??= { kind: 'enum', ...value.documentationMetadata,
          values: value.members.map(member => ({ name: member.key, value: member.value, ...member.documentationMetadata })) };
        return { $ref: `#/types/${value.name}` };
      default: throw Error(`Unsupported type: ${value.kind}`);
    }
  }
  const services = modules.filter(module => module.customTags.rpcKind !== 'events').map(module => ({
    name: module.customTags.serviceName!, typeName: module.name, platforms: module.platforms, ...module.documentationMetadata,
    methods: module.methods.map(method => ({ ...(!method.isAsync && { synchronous: true }), name: method.name, rpc: `${module.customTags.serviceName}.${method.name}`,
      platforms: method.platforms, ...inheritCatalogMetadata(module.documentationMetadata, method.documentationMetadata, method.platforms, method.name),
      params: method.positional ? { kind: 'tuple' as const, elements: method.parameters.map(p => ({ name: p.name, type: schema(p.type) })) }
        : method.parameters.length ? model(method.paramsName ?? `${module.name}${method.name[0].toUpperCase()}${method.name.slice(1)}Params`, method.parameters, method.paramsDocumentation) : null,
      result: schema(method.returnType) })),
    events: modules.filter(events => events.customTags.rpcKind === 'events' && events.customTags.serviceName === module.customTags.serviceName)
      .flatMap(events => {
        if (events.platforms.some(platform => !module.platforms.includes(platform as Platform))) {
          throw Error(`Events exceed service platforms: ${events.name}`);
        }
        const inherited = inheritCatalogMetadata(module.documentationMetadata, events.documentationMetadata, events.platforms, events.name);
        return events.methods.map(event => ({ name: event.name, rpc: `${module.customTags.serviceName}.${event.name}`,
          platforms: event.platforms, ...inheritCatalogMetadata(inherited, event.documentationMetadata, event.platforms, event.name),
          payload: schema(event.returnType) }));
      }),
  }));
  return { schemaVersion: 1, services, types };
}
