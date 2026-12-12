// Generates dist/build-info.json with SHA-256 of every source input that affects the compiled output.
// Java test SidecarDistSyncTest uses this to detect "src changed but dist not rebuilt".
import { createHash } from 'node:crypto';
import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const scriptDir = resolve(fileURLToPath(new URL('.', import.meta.url)));
const moduleRoot = resolve(scriptDir, '..');

function collectSources(dir) {
  const found = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = resolve(dir, entry.name);
    if (entry.isDirectory()) {
      found.push(...collectSources(full));
    } else if (entry.name.endsWith('.ts')) {
      found.push(full);
    }
  }
  return found;
}

const inputs = [
  ...collectSources(resolve(moduleRoot, 'src')),
  resolve(moduleRoot, 'tsconfig.json'),
  resolve(moduleRoot, 'package.json'),
];
inputs.sort();

const sources = {};
for (const file of inputs) {
  const rel = relative(moduleRoot, file).split(sep).join('/');
  sources[rel] = createHash('sha256').update(readFileSync(file)).digest('hex');
}

const info = {
  version: 1,
  generatedAt: new Date().toISOString(),
  sourceCount: inputs.length,
  sources,
};
const out = resolve(moduleRoot, 'dist', 'build-info.json');
writeFileSync(out, JSON.stringify(info, null, 2) + '\n', 'utf8');
console.log(`build-info written: ${inputs.length} source files -> ${out}`);
