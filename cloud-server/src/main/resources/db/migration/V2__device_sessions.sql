-- ============================================================================
-- FitnessAnalyzer cloud-server V2: stable device keys + real device sessions
--
-- Scope:
--   * fa_device gains a client-generated, account-stable device_key used to
--     look up the device on every workspace-scoped request (X-Device-Key).
--   * fa_device_session records the identity-provider session (Keycloak sid)
--     that registered the device. Revoking a device must terminate these
--     sessions at the IdP so refresh tokens stop working (invalid_grant).
--
-- Privacy/security:
--   * No health/business data is stored here.
--   * device_key is an opaque identifier, not a secret on its own; every access
--     is still authenticated by a validated JWT and scoped to its account.
--   * IdP session ids are server-observed (JWT sid claim), never client input.
-- ============================================================================

-- ---------------------------------------------------------------- fa_device
ALTER TABLE fa_device ADD COLUMN device_key text;

-- Legacy rows predate stable keys. Use the generated UUID as a one-time stable
-- key so the NOT NULL/unique constraints hold. Legacy rows have no session row
-- and therefore cannot be used until the client registers again with a key.
UPDATE fa_device SET device_key = id::text WHERE device_key IS NULL;

ALTER TABLE fa_device ALTER COLUMN device_key SET NOT NULL;

ALTER TABLE fa_device
    ADD CONSTRAINT ck_fa_device_key_len
        CHECK (char_length(device_key) BETWEEN 1 AND 100);

-- One row per (account, stable device key). Devices are workspace-scoped, so a
-- key reused in a different workspace is rejected by the service layer (409).
CREATE UNIQUE INDEX ux_fa_device_account_device_key
    ON fa_device (account_id, device_key)
    WHERE deleted_at IS NULL;

-- ------------------------------------------------------- fa_device_session
CREATE TABLE fa_device_session (
    id            uuid        PRIMARY KEY,
    device_id     uuid        NOT NULL,
    account_id    uuid        NOT NULL,
    workspace_id  uuid        NOT NULL,
    idp_sid       text        NOT NULL,
    subject       text        NOT NULL,
    state         text        NOT NULL DEFAULT 'ACTIVE',
    created_at    timestamptz NOT NULL DEFAULT now(),
    last_seen_at  timestamptz NOT NULL DEFAULT now(),
    expires_at    timestamptz NOT NULL,
    revoked_at    timestamptz,
    reason        text,
    CONSTRAINT fk_fa_device_session_device
        FOREIGN KEY (device_id) REFERENCES fa_device (id) ON DELETE CASCADE,
    CONSTRAINT fk_fa_device_session_account
        FOREIGN KEY (account_id) REFERENCES fa_account (id) ON DELETE RESTRICT,
    CONSTRAINT fk_fa_device_session_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT ux_fa_device_session_device_sid UNIQUE (device_id, idp_sid),
    CONSTRAINT ck_fa_device_session_state
        CHECK (state IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT ck_fa_device_session_sid_len
        CHECK (char_length(idp_sid) BETWEEN 1 AND 512),
    CONSTRAINT ck_fa_device_session_subject_len
        CHECK (char_length(subject) BETWEEN 1 AND 512),
    CONSTRAINT ck_fa_device_session_reason_len
        CHECK (reason IS NULL OR char_length(reason) <= 120),
    CONSTRAINT ck_fa_device_session_lifecycle
        CHECK (
            (state = 'ACTIVE' AND revoked_at IS NULL AND reason IS NULL)
            OR (state = 'REVOKED' AND revoked_at IS NOT NULL AND reason IS NOT NULL)
        )
);

CREATE INDEX idx_fa_device_session_account_workspace
    ON fa_device_session (account_id, workspace_id, state, expires_at);
CREATE INDEX idx_fa_device_session_device
    ON fa_device_session (device_id, state);
CREATE INDEX idx_fa_device_session_sid
    ON fa_device_session (idp_sid);
