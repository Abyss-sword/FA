ALTER TABLE fa_account DROP CONSTRAINT ck_fa_account_status;
ALTER TABLE fa_account ADD CONSTRAINT ck_fa_account_status
    CHECK (status IN ('ACTIVE','DISABLED','DELETING','DELETED'));
CREATE TABLE fa_account_session_epoch (
    issuer text NOT NULL, subject text NOT NULL, revoked_before timestamptz NOT NULL,
    PRIMARY KEY(issuer,subject)
);
CREATE TABLE fa_account_operation (
    receipt uuid PRIMARY KEY, account_id uuid NOT NULL REFERENCES fa_account(id),
    issuer text NOT NULL, subject text NOT NULL,
    operation text NOT NULL CHECK(operation IN ('DELETE_USER','LOGOUT_ALL')),
    state text NOT NULL DEFAULT 'PENDING' CHECK(state IN ('PENDING','DONE')),
    requested_at timestamptz NOT NULL DEFAULT now(), completed_at timestamptz,
    attempts integer NOT NULL DEFAULT 0,next_retry_at timestamptz NOT NULL DEFAULT now(),last_error text
);
CREATE INDEX idx_fa_account_operation_retry ON fa_account_operation(next_retry_at) WHERE state='PENDING';
