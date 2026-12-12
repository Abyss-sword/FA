-- Persist identity tuples and a revocation outbox. Old ambiguous identities fail closed.
DROP INDEX ux_fa_device_account_device_key;
CREATE UNIQUE INDEX ux_fa_device_account_workspace_key ON fa_device(account_id,workspace_id,device_key)
    WHERE deleted_at IS NULL;
ALTER TABLE fa_device_session ADD COLUMN issuer text;
UPDATE fa_device_session s SET issuer = i.issuer
FROM (SELECT account_id, subject, min(issuer) AS issuer FROM fa_identity_link
      GROUP BY account_id, subject HAVING count(DISTINCT issuer) = 1) i
WHERE s.account_id = i.account_id AND s.subject = i.subject;
UPDATE fa_device_session SET issuer = 'legacy:unverified', state = 'REVOKED',
    revoked_at = now(), reason = 'IDENTITY_REAUTH_REQUIRED' WHERE issuer IS NULL;
ALTER TABLE fa_device_session ALTER COLUMN issuer SET NOT NULL;
ALTER TABLE fa_device DROP CONSTRAINT ck_fa_device_state;
ALTER TABLE fa_device ADD CONSTRAINT ck_fa_device_state CHECK (state IN ('ACTIVE','REVOKING','REVOKED'));
ALTER TABLE fa_device_session DROP CONSTRAINT ck_fa_device_session_state;
ALTER TABLE fa_device_session DROP CONSTRAINT ck_fa_device_session_lifecycle;
ALTER TABLE fa_device_session ADD CONSTRAINT ck_fa_device_session_state
    CHECK (state IN ('ACTIVE','REVOKING','REVOKED'));
ALTER TABLE fa_device_session ADD CONSTRAINT ck_fa_device_session_lifecycle CHECK (
    (state = 'ACTIVE' AND revoked_at IS NULL AND reason IS NULL) OR
    (state IN ('REVOKING','REVOKED') AND revoked_at IS NOT NULL AND reason IS NOT NULL));

CREATE TABLE fa_idp_session_guard (
    issuer text NOT NULL, subject text NOT NULL, sid text NOT NULL,
    account_id uuid NOT NULL REFERENCES fa_account(id), device_key text NOT NULL,
    state text NOT NULL CHECK (state IN ('ACTIVE','REVOKING','REVOKED')),
    attempts integer NOT NULL DEFAULT 0, next_retry_at timestamptz NOT NULL DEFAULT now(),
    last_error text, updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (issuer, subject, sid)
);
-- A sid historically reused with different keys is unsafe. Require a fresh login.
INSERT INTO fa_idp_session_guard (issuer,subject,sid,account_id,device_key,state)
SELECT s.issuer,s.subject,s.idp_sid,s.account_id,min(d.device_key),
    CASE WHEN bool_and(s.state = 'ACTIVE') AND count(DISTINCT d.device_key) = 1
         THEN 'ACTIVE' ELSE 'REVOKING' END
FROM fa_device_session s JOIN fa_device d ON d.id = s.device_id
GROUP BY s.issuer,s.subject,s.idp_sid,s.account_id;
UPDATE fa_device_session s SET state = 'REVOKING', revoked_at = COALESCE(revoked_at,now()),
    reason = COALESCE(reason,'SESSION_SECURITY_UPGRADE')
FROM fa_idp_session_guard g WHERE s.issuer=g.issuer AND s.subject=g.subject
    AND s.idp_sid=g.sid AND g.state='REVOKING';
CREATE INDEX idx_fa_idp_session_retry ON fa_idp_session_guard(next_retry_at) WHERE state='REVOKING';
