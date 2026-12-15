import type ts from 'typescript';

export type Platform = 'ios' | 'android';
export type Language = 'dart' | 'swift' | 'kotlin' | 'typescript' | 'cpp';

export interface Documentation {
  description?: string;
  examples?: unknown[];
  deprecated?: string;
  internal?: boolean;
  minVersion?: Partial<Record<Platform, string>>;
}

interface Metadata {
  documentationMetadata?: Documentation;
  platforms?: Platform[];
}

export interface ContractField extends Metadata {
  name: string;
  type: ContractType;
}

export interface ContractEnumField extends Metadata {
  key: string;
  value: string | number;
}

export type ContractType =
  | { kind: 'basicType'; value: 'string' | 'number' | 'boolean'; wire?: 'int32' | 'int64' }
  | { kind: 'optionalType'; wrappedType: ContractType }
  | { kind: 'arrayType'; elementType: ContractType }
  | ({ kind: 'interfaceType'; name?: string; members: ContractField[] } & Metadata)
  | ({ kind: 'enumType'; name: string; subType: 'string' | 'number'; members: ContractEnumField[] } & Metadata)
  | { kind: 'tupleType' | 'dictionaryType' | 'predefinedType' | 'literalType' | 'unionType' };

export interface ContractMethod extends Metadata {
  iosExecution?: 'main' | 'background';
  androidExecution?: 'main' | 'background';
  name: string;
  positional?: boolean;
  parameters: ContractField[];
  returnType: ContractType | null;
  isAsync: boolean;
  platforms: Platform[];
  paramsName?: string | null;
  paramsDocumentation?: Documentation;
}

export interface ContractModule extends Metadata {
  name: string;
  members: ContractField[];
  methods: ContractMethod[];
  platforms: Platform[];
  customTags: { serviceName?: string; rpcKind?: string };
}

export type DocumentedNode = ts.Node & {
  name?: ts.DeclarationName;
  jsDoc?: readonly ts.JSDoc[];
};

export interface Schema {
  kind?: 'void' | 'string' | 'number' | 'boolean' | 'array' | 'tuple';
  elements?: Array<{ name: string; type: Schema }>;
  wire?: 'int32' | 'int64';
  $ref?: string;
  nullable?: boolean;
  items?: Schema;
}

export interface TypeDefinition extends Documentation {
  kind: 'object' | 'enum';
  fields?: Array<Documentation & { name: string; required: boolean; platforms: Platform[]; type: Schema }>;
  values?: Array<Documentation & { name: string; value: string | number }>;
}

export interface Manifest {
  schemaVersion: 1;
  services: Array<Documentation & {
    name: string;
    typeName: string;
    platforms: Platform[];
    methods: Array<Documentation & { name: string; rpc: string; synchronous?: boolean; platforms: Platform[]; params: Schema | null; result: Schema }>;
    events: Array<Documentation & { name: string; rpc: string; platforms: Platform[]; payload: Schema }>;
  }>;
  types: Record<string, TypeDefinition>;
}

export interface CodegenTarget {
  platform?: Platform;
  path: string;
  services?: string[];
  kotlinPackage?: string;
  swiftAccess?: 'internal' | 'public';
  binaryCodec?: boolean;
}

export interface CodegenConfig {
  /** Explicitly opt into Dart SDK formatting; default generation requires only Node.js. */
  formatDart?: boolean;
  /** Opt out of generating NativeRPCBinaryCodable / Flutter FFI bindings (defaults to true). */
  binaryCodec?: boolean;
  source: string[];
  targets: Partial<Record<Language, string | CodegenTarget | CodegenTarget[]>>;
  manifest?: string;
  kotlinPackage?: string;
}

export interface Snapshot {
  schemaVersion: 1;
  source: {
    repo: string;
    sourceId: string;
    branch: string;
    commit: string;
    dirty: boolean;
    config: string;
    files: string[];
    complete: boolean;
  };
  manifest: Manifest;
}
