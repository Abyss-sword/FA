import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { realmConfig } from '../render-config.mjs';
test('production realm has no password grant, implicit flow, insecure SMTP or HTTP redirects',()=>{
  const realm=realmConfig({site:'fa.example',auth:'auth.example',webSecret:'w'.repeat(64),adminSecret:'a'.repeat(64),
    smtp:{host:'smtp.example',from:'fa@example',user:'fa'},smtpPassword:'s'.repeat(64)});
  assert.equal(realm.sslRequired,'all'); assert.equal(realm.registrationAllowed,false);
  assert.equal(realm.smtpServer.starttls,'true');assert.equal(realm.bruteForceProtected,true);
  assert.equal(realm.revokeRefreshToken,true);
  for(const client of realm.clients) {assert.equal(client.directAccessGrantsEnabled,false);assert.equal(client.implicitFlowEnabled,undefined===client.implicitFlowEnabled?undefined:false);}
  assert.deepEqual(realm.clients[1].redirectUris,['https://fa.example/auth/callback']);
});
test('production edge binds loopback and blocks administration; deployment has persistent data and backups',()=>{
  const compose=fs.readFileSync(new URL('../compose.yml',import.meta.url),'utf8');
  assert.match(compose,/127\.0\.0\.1:8443:443/);assert.match(compose,/KC_HTTP_ENABLED: "false"/);
  assert.match(compose,/sslmode=verify-full/);assert.match(compose,/pgdata:/);assert.match(compose,/backup-passphrase/);
  const edge=fs.readFileSync(new URL('../nginx.conf.template',import.meta.url),'utf8');
  assert.match(edge,/limit_req_status 429/);assert.match(edge,/proxy_ssl_verify on/);assert.match(edge,/admin\|management\|metrics\|internal/);
});

test('website container has the PWA, release catalog, persistent feedback and real SMTP wiring',()=>{
  const compose=fs.readFileSync(new URL('../compose.yml',import.meta.url),'utf8');
  const dockerfile=fs.readFileSync(new URL('../Dockerfile.website',import.meta.url),'utf8');
  assert.match(compose,/FA_WEB_TRUST_PROXY: "1"/);
  assert.match(compose,/FA_WEB_DATA_DIR: \/data/);
  assert.match(compose,/webdata:\/data/);
  assert.match(compose,/FITNESSANALYZER_RELEASES_DIR: \/srv\/releases/);
  assert.match(compose,/\$\{FA_RELEASES_DIR:\?Required\}:\/srv\/releases:ro/);
  assert.match(compose,/FITNESSANALYZER_MOBILE_DIR: \/app\/src\/resources\/mobile/);
  assert.match(compose,/FA_WEB_SMTP_PASSWORD_FILE: \/run\/secrets\/smtp-password/);
  assert.match(compose,/FA_WEB_SMTP_TO: \$\{FA_FEEDBACK_TO:\?Required\}/);
  assert.match(dockerfile,/COPY --chown=node:node src\/resources\/mobile/);
  assert.match(dockerfile,/mkdir -p \/data/);
});

test('edge allows exactly the sync push size the BFF accepts',()=>{
  const edge=fs.readFileSync(new URL('../nginx.conf.template',import.meta.url),'utf8');
  const block=/location \/api\/sync\/ \{([^}]*)\}/.exec(edge);
  assert.ok(block,'missing /api/sync/ location');
  assert.match(block[1],/client_max_body_size 2m/);
  assert.match(block[1],/proxy_pass https:\/\/website:8090/);
  assert.match(edge,/client_max_body_size 64k/);
});

test('render-config writes the release mount and feedback SMTP values',()=>{
  const source=fs.readFileSync(new URL('../render-config.mjs',import.meta.url),'utf8');
  assert.match(source,/FA_RELEASES_DIR/);
  assert.match(source,/FA_FEEDBACK_TO/);
  assert.match(source,/FA_SMTP_HOST/);
  assert.match(source,/Development SMTP is forbidden/);
});
