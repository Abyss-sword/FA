import fs from 'node:fs';
const targets=['https://cloud:8081/internal/health','https://keycloak:9000/health/ready','https://website:8090/healthz'];
async function check() {
  const checks=await Promise.all(targets.map(async url=>{
    try {const r=await fetch(url,{signal:AbortSignal.timeout(8000)});const body=await r.json();
      return {service:new URL(url).hostname,ok:r.ok && body.status==='UP',pending:body.pendingRevocations??null,denied:body.deniedLastFiveMinutes??null};
    } catch {return {service:new URL(url).hostname,ok:false};}
  }));
  const record={event:checks.every(c=>c.ok)?'health_ok':'audit_alert',time:new Date().toISOString(),checks};
  fs.writeFileSync('/tmp/fa-health.json',JSON.stringify(record));console.log(JSON.stringify(record));
  if(record.event==='audit_alert' && process.env.FA_ALERT_WEBHOOK_FILE) {
    const webhook=fs.readFileSync(process.env.FA_ALERT_WEBHOOK_FILE,'utf8').trim();
    await fetch(webhook,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(record),signal:AbortSignal.timeout(5000)}).catch(()=>{});
  }
}
await check();setInterval(check,30000);
