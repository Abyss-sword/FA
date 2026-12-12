import { spawn } from 'node:child_process';
import { readFileSync } from 'node:fs';
const prod = 'agent-sidecar/production';
const manifest = JSON.parse(readFileSync(prod + '/manifest.json', 'utf8').replace(/^\uFEFF/, ''));
console.log('MANIFEST', manifest.artifact, manifest.bundleVersion, manifest.nodeVersion);
const p = spawn(prod + '/fa-pi-supervisor.exe', ['--', prod + '/node.exe', prod + '/app/dist/main.js'], {
  env: { ...process.env, PI_SIDECAR_TOOL_EXEC: 'proxy', PI_SIDECAR_MODEL_MODE: 'mock' },
  stdio: ['pipe','pipe','pipe']
});
let out = '', err = '';
p.stdout.on('data', d => { out += d; if (out.includes('\"type\":\"ready\"')) { console.log('READY_OK'); p.kill(); setTimeout(() => process.exit(0), 200); } });
p.stderr.on('data', d => { err += d; });
p.on('exit', (c,s) => { console.log('EXIT', c, s); console.log('ERR', err.slice(0,300)); const ready = out.split('\n').find(l => l.includes('"type":"ready"')); console.log('READY', ready ? ready.slice(0,180) : 'NONE'); process.exit(ready ? 0 : 1); });
p.stdin.write(JSON.stringify({v:1,type:'hello',id:'prod-smoke',protocolVersion:1}) + '\n');
setTimeout(() => { console.log('TIMEOUT'); p.kill(); }, 8000);