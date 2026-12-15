import fs from 'node:fs';
import path from 'node:path';
import ts from 'typescript';

// Emit plain ESM JS so the published CLI runs without type-stripping inside node_modules.
const root = import.meta.dirname;
const output = path.join(root, 'dist');
fs.rmSync(output, { recursive: true, force: true });
fs.mkdirSync(output);

for (const name of ['cpp', 'native', 'generate', 'scan', 'metadata', 'types']) {
  const source = fs.readFileSync(path.join(root, `${name}.ts`), 'utf8');
  const result = ts.transpileModule(source, {
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext },
    transformers: {
      before: [context => sourceFile => {
        const visit: ts.Visitor = node => {
          if (ts.isStringLiteral(node) && node.text.startsWith('./') && node.text.endsWith('.ts')) {
            return context.factory.createStringLiteral(node.text.slice(0, -3) + '.js');
          }
          return ts.visitEachChild(node, visit, context);
        };
        return ts.visitNode(sourceFile, visit) as ts.SourceFile;
      }],
    },
  });
  fs.writeFileSync(path.join(output, `${name}.js`), result.outputText);
}

fs.cpSync(path.join(root, 'templates'), path.join(output, 'templates'), { recursive: true });
fs.copyFileSync(path.join(root, 'parser-tsconfig.json'), path.join(output, 'parser-tsconfig.json'));
