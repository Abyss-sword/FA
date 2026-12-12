import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const dir=path.dirname(fileURLToPath(import.meta.url));
const env=process.env;
function required(key) { if(!env[key]) throw new Error('Required: '+key); return env[key]; }
function secret(name) {
  const value=fs.readFileSync(path.join(required('FA_SECRETS_DIR'),name),'utf8').trim();
  if(value.length<32) throw new Error('Secret must be at least 32 characters: '+name);
  return value;
}
export function realmConfig({site,auth,webSecret,adminSecret,smtp,smtpPassword}) {
  return {
    realm:'fitnessanalyzer',enabled:true,displayName:'FitnessAnalyzer',sslRequired:'all',
    registrationAllowed:false,registrationEmailAsUsername:true,loginWithEmailAllowed:true,
    verifyEmail:true,resetPasswordAllowed:true,duplicateEmailsAllowed:false,
    bruteForceProtected:true,failureFactor:5,waitIncrementSeconds:60,maxFailureWaitSeconds:900,
    permanentLockout:false,passwordPolicy:'length(12) and digits(1) and lowerCase(1) and upperCase(1) and specialChars(1)',
    accessTokenLifespan:300,ssoSessionIdleTimeout:1800,ssoSessionMaxLifespan:28800,
    revokeRefreshToken:true,refreshTokenMaxReuse:0,eventsEnabled:true,eventsExpiration:2592000,
    adminEventsEnabled:true,adminEventsDetailsEnabled:false,
    smtpServer:{host:smtp.host,port:'587',from:smtp.from,user:smtp.user,password:smtpPassword,
      auth:'true',starttls:'true',ssl:'false'},
    clientScopes:[
      {name:'basic',protocol:'openid-connect',protocolMappers:[
        {name:'sub',protocol:'openid-connect',protocolMapper:'oidc-sub-mapper',config:{'access.token.claim':'true','introspection.token.claim':'true'}},
        {name:'auth_time',protocol:'openid-connect',protocolMapper:'oidc-usersessionmodel-note-mapper',config:{'user.session.note':'AUTH_TIME','claim.name':'auth_time','jsonType.label':'long','access.token.claim':'true','id.token.claim':'true','introspection.token.claim':'true'}}]},
      {name:'profile',protocol:'openid-connect',protocolMappers:[
        {name:'full name',protocol:'openid-connect',protocolMapper:'oidc-full-name-mapper',config:{'access.token.claim':'true','id.token.claim':'true'}},
        {name:'username',protocol:'openid-connect',protocolMapper:'oidc-usermodel-property-mapper',config:{'user.attribute':'username','claim.name':'preferred_username','jsonType.label':'String','access.token.claim':'true','id.token.claim':'true'}}]},
      {name:'email',protocol:'openid-connect',protocolMappers:[
        {name:'email',protocol:'openid-connect',protocolMapper:'oidc-usermodel-property-mapper',config:{'user.attribute':'email','claim.name':'email','jsonType.label':'String','access.token.claim':'true','id.token.claim':'true'}},
        {name:'verified',protocol:'openid-connect',protocolMapper:'oidc-usermodel-property-mapper',config:{'user.attribute':'emailVerified','claim.name':'email_verified','jsonType.label':'boolean','access.token.claim':'true','id.token.claim':'true'}}]},
      {name:'kc-admin-api',protocol:'openid-connect',attributes:{'include.in.token.scope':'true'}},{name:'fa-api',protocol:'openid-connect',
      protocolMappers:[{name:'cloud-audience',protocol:'openid-connect',protocolMapper:'oidc-audience-mapper',
        config:{'included.custom.audience':'fitnessanalyzer-cloud-api','access.token.claim':'true','id.token.claim':'false'}}]}],
    clients:[
      {clientId:'fitnessanalyzer-desktop',publicClient:true,standardFlowEnabled:true,
        directAccessGrantsEnabled:false,implicitFlowEnabled:false,serviceAccountsEnabled:false,
        redirectUris:['http://127.0.0.1:49213/callback'],webOrigins:[],
        defaultClientScopes:['basic','profile','email','fa-api'],
        attributes:{'pkce.code.challenge.method':'S256','post.logout.redirect.uris':'http://127.0.0.1:49213/logout'}},
      {clientId:'fitnessanalyzer-web',publicClient:false,secret:webSecret,standardFlowEnabled:true,
        directAccessGrantsEnabled:false,implicitFlowEnabled:false,serviceAccountsEnabled:false,
        redirectUris:['https://'+site+'/auth/callback'],webOrigins:['https://'+site],
        defaultClientScopes:['basic','profile','email','fa-api'],
        attributes:{'pkce.code.challenge.method':'S256','post.logout.redirect.uris':'https://'+site+'/'}},
      {clientId:'fitnessanalyzer-device-admin',publicClient:false,secret:adminSecret,
        standardFlowEnabled:false,directAccessGrantsEnabled:false,implicitFlowEnabled:false,serviceAccountsEnabled:true,
        defaultClientScopes:['basic','kc-admin-api'],protocolMappers:[
          {name:'admin roles',protocol:'openid-connect',protocolMapper:'oidc-usermodel-client-role-mapper',config:{
            'usermodel.clientRoleMapping.clientId':'realm-management','claim.name':'resource_access.realm-management.roles',
            'jsonType.label':'String','multivalued':'true','access.token.claim':'true'}}]}
    ],
    users:[{username:'service-account-fitnessanalyzer-device-admin',enabled:true,
      serviceAccountClientId:'fitnessanalyzer-device-admin',
      clientRoles:{'realm-management':['manage-users','view-users','query-users']}}]
  };
}
if(process.argv[1]===fileURLToPath(import.meta.url)) {
  const site=required('SITE_HOST'),auth=required('AUTH_HOST'),api=required('API_HOST');
  for(const value of [site,auth,api]) if(!/^[a-z0-9.-]+$/.test(value)) throw new Error('Invalid DNS hostname');
  const smtp={host:required('FA_SMTP_HOST'),user:required('FA_SMTP_USER'),from:required('FA_SMTP_FROM')};
  if(/localhost|127\.0\.0\.1|mailhog|\.local$/.test(smtp.host)) throw new Error('Development SMTP is forbidden');
  const feedbackTo=env.FA_FEEDBACK_TO||smtp.from;
  if(!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(feedbackTo)) throw new Error('FA_FEEDBACK_TO must be an email address');
  const releasesDir=path.resolve(required('FA_RELEASES_DIR'));
  let releasesStat;
  try { releasesStat=fs.statSync(releasesDir); } catch { throw new Error('FA_RELEASES_DIR does not exist: '+releasesDir); }
  if(!releasesStat.isDirectory()) throw new Error('FA_RELEASES_DIR must be a directory');
  const lock=JSON.parse(fs.readFileSync(path.join(dir,'images.lock.json'),'utf8'));
  for(const value of Object.values(lock)) if(!/@sha256:[a-f0-9]{64}$/.test(value)) throw new Error('Images must be digest-pinned');
  const output=path.join(dir,'generated');fs.mkdirSync(output,{recursive:true,mode:0o700});
  fs.writeFileSync(path.join(output,'realm.json'),JSON.stringify(realmConfig({site,auth,smtp,
    smtpPassword:secret('smtp-password'),webSecret:secret('web-client-secret'),adminSecret:secret('device-admin-secret')}),null,2),{mode:0o600});
  const variables={...lock,SITE_HOST:site,AUTH_HOST:auth,API_HOST:api,
    FA_SECRETS_DIR:path.resolve(required('FA_SECRETS_DIR')).replaceAll('\\','/'),
    FA_BACKUP_DIR:path.resolve(required('FA_BACKUP_DIR')).replaceAll('\\','/'),
    FA_RELEASES_DIR:releasesDir.replaceAll('\\','/'),
    FA_SMTP_HOST:smtp.host,FA_SMTP_USER:smtp.user,FA_SMTP_FROM:smtp.from,FA_FEEDBACK_TO:feedbackTo,
    KC_DB_PASSWORD:secret('keycloak-db-password'),KC_BOOTSTRAP_ADMIN_USERNAME:required('KC_BOOTSTRAP_ADMIN_USERNAME'),
    KC_BOOTSTRAP_ADMIN_PASSWORD:secret('keycloak-admin-password')};
  // Literal values with newlines, quotes or dollar interpolation are rejected rather than misrendered.
  for(const [key,value] of Object.entries(variables)) if(/[\r\n'"$]/.test(value)) throw new Error('Unsupported env characters in '+key);
  fs.writeFileSync(path.join(output,'compose.env'),Object.entries(variables).map(([k,v])=>k+'='+v).join('\n')+'\n',{mode:0o600});
  console.log('Rendered protected realm and compose environment; no service started.');
}
