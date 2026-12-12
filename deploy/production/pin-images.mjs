// Anonymous public registry metadata only. Does not pull/run images or contact paid services.
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
const run=promisify(execFile);
const curl=async (url,headersOnly=false)=>{
  const args=['-fsS','--max-time','30'];
  if(process.platform==='win32') args.push('--ssl-revoke-best-effort');
  if(headersOnly) args.push('-I','-H','Accept: application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.oci.image.index.v1+json');
  const {stdout}=await run(process.platform==='win32'?'curl.exe':'curl',[...args,url],{maxBuffer:2*1024*1024});return stdout;
};
const sources={POSTGRES_IMAGE:['library/postgres','16-bookworm'],NODE_IMAGE:['library/node','24-bookworm-slim'],
  NGINX_IMAGE:['library/nginx','1.28-alpine'],JAVA_IMAGE:['library/eclipse-temurin','25-jre'],
  MAVEN_IMAGE:['library/maven','3.9.12-eclipse-temurin-25']};
const result={};
await Promise.all(Object.entries(sources).map(async ([name,[repo,tag]])=>{
  const info=JSON.parse(await curl('https://hub.docker.com/v2/repositories/'+repo+'/tags/'+tag));
  if(!/^sha256:[a-f0-9]{64}$/.test(info.digest)) throw new Error('Registry digest missing for '+repo);
  result[name]=repo.replace('library/','')+':'+tag+'@'+info.digest;
}));
const headers=await curl('https://quay.io/v2/keycloak/keycloak/manifests/26.8.2',true);
const digest=headers.match(/docker-content-digest:\s*(sha256:[a-f0-9]{64})/i)?.[1];
if(!digest) throw new Error('Keycloak registry digest missing');
result.KEYCLOAK_IMAGE='quay.io/keycloak/keycloak:26.8.2@'+digest;
fs.writeFileSync(fileURLToPath(new URL('./images.lock.json',import.meta.url)),JSON.stringify(result,null,2)+'\n');
console.log('Pinned '+Object.keys(result).length+' public image manifests.');
