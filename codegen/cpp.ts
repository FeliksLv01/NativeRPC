import type { ContractMethod, ContractModule, ContractType, Platform } from './types.ts';

type Shape = ['Void' | 'Int32' | 'String' | 'Double' | 'Bool'] | ['Array' | 'Optional', Shape]
  | ['Enum', string[]] | ['Object' | 'Arguments', [string, Shape][]];

const primitiveKinds = { number: 'Double', string: 'String', boolean: 'Bool' } as const;

function shape(type: ContractType | null, platform: Platform): Shape {
  if (!type) return ['Void'];
  switch (type.kind) {
    case 'basicType':
      if (type.wire === 'int64') throw Error('Int64 requires BigInt on JSI. Use a JSON client or a string instead.');
      return [type.wire === 'int32' ? 'Int32' : primitiveKinds[type.value]];
    case 'optionalType': return ['Optional', shape(type.wrappedType, platform)];
    case 'arrayType': return ['Array', shape(type.elementType, platform)];
    case 'interfaceType': return ['Object', type.members.filter(f => !f.platforms || f.platforms.includes(platform))
      .map((f): [string, Shape] => [f.name, shape(f.type, platform)])];
    case 'enumType':
      if (type.subType !== 'string') throw Error('Only string enums are supported');
      return ['Enum', type.members.map(m => String(m.value))];
    default: throw Error('Unsupported C++ binary type: ' + type.kind);
  }
}

// Use size-aware literals so embedded NULs and non-ASCII enum values survive C++ parsing.
function literal(value: string) {
  const bytes = Buffer.from(value);
  const escaped = Array.from(bytes, b => b >= 32 && b < 127 && ![34, 92].includes(b)
    ? String.fromCharCode(b) : '\\' + b.toString(8).padStart(3, '0')).join('');
  return `std::string_view{"${escaped}", ${bytes.length}}`;
}

function methodLayout(method: ContractMethod, platform: Platform) {
  const params: Shape = method.positional
    ? ['Arguments', method.parameters.map((p): [string, Shape] => [p.name, shape(p.type, platform)])]
    : shape(method.parameters.length ? {kind: 'interfaceType', members: method.parameters} : null, platform);
  const result = shape(method.returnType, platform);
  let hash = 0xcbf29ce484222325n;
  for (const byte of Buffer.from(JSON.stringify(['nrpc-binary-v1', !method.isAsync, params, result]))) {
    hash = BigInt.asUintN(64, (hash ^ BigInt(byte)) * 0x100000001b3n);
  }
  return {params, result, hash: hash.toString(16).padStart(16, '0')};
}

// Embed exact hexadecimal strings in JS so all 64 bits survive on every engine.
export function typescriptLayout(method: ContractMethod) {
  const ios = methodLayout(method, 'ios').hash, android = methodLayout(method, 'android').hash;
  return ios === android ? `'${ios}'` : `this.client.platform === 'ios' ? '${ios}' : '${android}'`;
}

export function cppSchema(modules: ContractModule[], platform: Platform) {
  const ids = new Map<string, number>();
  const types: string[] = [], fields: string[] = [], objects: string[] = [], enums: string[] = [];
  const literals: string[] = [], methods: string[] = [];
  function intern(value: Shape): number {
    const key = JSON.stringify(value);
    const existing = ids.get(key);
    if (existing !== undefined) return existing;
    let descriptor = 'TypeKind::' + value[0];
    switch (value[0]) {
      case 'Array': case 'Optional':
        descriptor += ', &types[' + intern(value[1]) + ']';
        break;
      case 'Enum': {
        const start = literals.length;
        literals.push(...value[1].map(literal));
        descriptor += `, nullptr, nullptr, &enums[${enums.length}]`;
        enums.push(`{literals.data() + ${start}, ${value[1].length}}`);
        break;
      }
      case 'Arguments': case 'Object': {
        const members = value[1].map(([name, member]) => `{"${name}", &types[${intern(member)}]}`);
        descriptor += `, nullptr, &objects[${objects.length}]`;
        objects.push(members.length ? `{fields.data() + ${fields.length}, ${members.length}}` : '{nullptr, 0}');
        fields.push(...members);
        break;
      }
    }
    const id = types.length;
    types.push('{' + descriptor + '}');
    ids.set(key, id);
    return id;
  }
  for (const module of modules) {
    if (module.customTags.rpcKind === 'events' || !module.platforms.includes(platform)) continue;
    for (const method of module.methods.filter(m => m.platforms.includes(platform))) {
      const {params, result, hash} = methodLayout(method, platform);
      methods.push(`{"${module.customTags.serviceName}.${method.name}", &types[${intern(params)}], &types[${intern(result)}], 0x${hash}ULL, ${!method.isAsync}}`);
    }
  }
  function table(type: string, name: string, entries: string[]) {
    return `inline constexpr std::array<${type}, ${entries.length}> ${name}{{\n${entries.map(e => '  ' + e + ',').join('\n')}\n}};`;
  }
  return {
    typeCount: types.length,
    tables: [table('std::string_view', 'literals', literals), table('EnumDesc', 'enums', enums),
      table('FieldDesc', 'fields', fields), table('ObjectDesc', 'objects', objects),
      table('TypeDesc', 'types', types), table('MethodDesc', 'methods', methods)].join('\n'),
  };
}
