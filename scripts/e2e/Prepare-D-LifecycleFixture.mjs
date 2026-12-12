import fs from 'node:fs';
import crypto from 'node:crypto';
const base='http://127.0.0.1:8180';
const token=await fetch(base+'/realms/master/protocol/openid-connect/token',{method:'POST',body:new URLSearchParams({
  grant_type:'password',client_id:'admin-cli',username:'admin',password:process.env.FA_LOCAL_ADMIN_PASSWORD||'adm_local_2026'})}).then(r=>r.json());
if(!token.access_token)throw new Error('Local test administrator is unavailable');
const user='fa.34d.lifecycle.'+Date.now()+'@fitnessanalyzer.example';const password='Fa34D!'+crypto.randomBytes(18).toString('hex');
const realm=process.env.FA_TEST_REALM||'fitnessanalyzer';
const response=await fetch(base+'/admin/realms/'+realm+'/users',{method:'POST',headers:{Authorization:'Bearer '+token.access_token,'Content-Type':'application/json'},body:JSON.stringify({
  username:user,email:user,emailVerified:true,enabled:true,firstName:'Isolated',lastName:'Lifecycle',
  credentials:[{type:'password',value:password,temporary:false}]})});
if(response.status!==201)throw new Error('Could not create isolated user: '+response.status);
fs.writeFileSync('.runtime-tmp/lifecycle.env.ps1',`$env:FA_LIFECYCLE_USER='${user}'\n$env:FA_LIFECYCLE_PASSWORD='${password}'\n`,{mode:0o600});
console.log('Created a disposable local IdP user; credentials stay in the ignored runtime directory.');
