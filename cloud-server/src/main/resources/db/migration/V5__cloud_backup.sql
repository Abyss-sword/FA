-- ============================================================================
-- FitnessAnalyzer cloud-server · E2EE cloud backup (3.5-A)
-- Version: V5
--
-- Scope: encrypted backup-container metadata, resumable upload sessions, stored
-- ciphertext objects, workspace recovery-key envelopes, storage quota, retention
-- policy and asynchronous deletion tasks.
--
-- Privacy/security rules:
--   * No plaintext backup content, no key material and no recovery passphrase is
--     stored here. Key envelopes are client-side encrypted (AES-256-GCM).
--   * object_key is always a server-generated relative path; client paths are
--     never persisted or used for storage access.
--   * workspace_id is a resource identifier; every query is additionally scoped
--     by the OWNER membership resolved in the service layer.
-- ============================================================================

CREATE TABLE fa_backup_manifest (
    id                     uuid        PRIMARY KEY,
    workspace_id           uuid        NOT NULL,
    created_by_account_id  uuid        NOT NULL,
    device_id              uuid,
    client_backup_id       uuid        NOT NULL,
    state                  text        NOT NULL DEFAULT 'PENDING',
    container_format       text,
    cipher_suite           text,
    schema_version         integer,
    scope_summary          jsonb       NOT NULL DEFAULT '{}'::jsonb,
    key_version            integer,
    chunk_size             integer,
    chunk_count            integer,
    plaintext_bytes        bigint,
    ciphertext_bytes       bigint,
    content_sha256         text,
    public_manifest        jsonb       NOT NULL,
    created_at             timestamptz NOT NULL DEFAULT now(),
    committed_at           timestamptz,
    deleted_at             timestamptz,
    retention_expires_at   timestamptz,
    CONSTRAINT fk_fa_backup_manifest_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_fa_backup_manifest_account
        FOREIGN KEY (created_by_account_id) REFERENCES fa_account (id) ON DELETE RESTRICT,
    CONSTRAINT fk_fa_backup_manifest_device
        FOREIGN KEY (device_id) REFERENCES fa_device (id) ON DELETE SET NULL,
    CONSTRAINT ux_fa_backup_manifest_client
        UNIQUE (workspace_id, client_backup_id),
    CONSTRAINT ck_fa_backup_manifest_state
        CHECK (state IN ('PENDING', 'COMMITTED', 'DELETING', 'DELETED', 'ABORTED')),
    CONSTRAINT ck_fa_backup_manifest_container
        CHECK (container_format IS NULL OR container_format IN ('FABK-1')),
    CONSTRAINT ck_fa_backup_manifest_cipher
        CHECK (cipher_suite IS NULL OR cipher_suite IN ('AES-256-GCM-CHUNKED-1')),
    CONSTRAINT ck_fa_backup_manifest_schema
        CHECK (schema_version IS NULL OR schema_version BETWEEN 1 AND 10000),
    CONSTRAINT ck_fa_backup_manifest_key_version
        CHECK (key_version IS NULL OR key_version > 0),
    CONSTRAINT ck_fa_backup_manifest_chunk_size
        CHECK (chunk_size IS NULL OR chunk_size BETWEEN 65536 AND 4194304),
    CONSTRAINT ck_fa_backup_manifest_chunk_count
        CHECK (chunk_count IS NULL OR chunk_count BETWEEN 0 AND 4096),
    CONSTRAINT ck_fa_backup_manifest_plaintext
        CHECK (plaintext_bytes IS NULL OR plaintext_bytes >= 0),
    CONSTRAINT ck_fa_backup_manifest_ciphertext
        CHECK (ciphertext_bytes IS NULL OR ciphertext_bytes >= 0),
    CONSTRAINT ck_fa_backup_manifest_sha
        CHECK (content_sha256 IS NULL OR content_sha256 ~ '^[0-9a-f]{64}$')
);
CREATE INDEX idx_fa_backup_manifest_list
    ON fa_backup_manifest (workspace_id, state, created_at DESC);

CREATE TABLE fa_backup_upload (
    id               uuid        PRIMARY KEY,
    backup_id        uuid        NOT NULL,
    workspace_id     uuid        NOT NULL,
    account_id       uuid        NOT NULL,
    device_id        uuid,
    state            text        NOT NULL DEFAULT 'OPEN',
    expected_chunks  integer     NOT NULL,
    chunk_size       integer     NOT NULL,
    bytes_received   bigint      NOT NULL DEFAULT 0,
    expires_at       timestamptz NOT NULL,
    revision         bigint      NOT NULL DEFAULT 1,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT fk_fa_backup_upload_backup
        FOREIGN KEY (backup_id) REFERENCES fa_backup_manifest (id) ON DELETE CASCADE,
    CONSTRAINT fk_fa_backup_upload_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_fa_backup_upload_account
        FOREIGN KEY (account_id) REFERENCES fa_account (id) ON DELETE RESTRICT,
    CONSTRAINT fk_fa_backup_upload_device
        FOREIGN KEY (device_id) REFERENCES fa_device (id) ON DELETE SET NULL,
    CONSTRAINT ux_fa_backup_upload_backup UNIQUE (backup_id),
    CONSTRAINT ck_fa_backup_upload_state
        CHECK (state IN ('OPEN', 'COMMITTING', 'COMMITTED', 'ABORTED', 'EXPIRED')),
    CONSTRAINT ck_fa_backup_upload_expected
        CHECK (expected_chunks BETWEEN 1 AND 4096),
    CONSTRAINT ck_fa_backup_upload_chunk_size
        CHECK (chunk_size BETWEEN 65536 AND 4194304),
    CONSTRAINT ck_fa_backup_upload_bytes
        CHECK (bytes_received >= 0),
    CONSTRAINT ck_fa_backup_upload_revision
        CHECK (revision >= 1)
);
CREATE INDEX idx_fa_backup_upload_state
    ON fa_backup_upload (workspace_id, state, expires_at);

CREATE TABLE fa_backup_object (
    id                 uuid        PRIMARY KEY,
    backup_id          uuid        NOT NULL,
    chunk_index        integer     NOT NULL,
    object_key         text        NOT NULL,
    sha256             text        NOT NULL,
    ciphertext_bytes   integer     NOT NULL,
    created_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT fk_fa_backup_object_backup
        FOREIGN KEY (backup_id) REFERENCES fa_backup_manifest (id) ON DELETE CASCADE,
    CONSTRAINT ux_fa_backup_object_key UNIQUE (object_key),
    CONSTRAINT ux_fa_backup_object_chunk UNIQUE (backup_id, chunk_index),
    CONSTRAINT ck_fa_backup_object_index CHECK (chunk_index >= 0),
    CONSTRAINT ck_fa_backup_object_sha
        CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_fa_backup_object_bytes CHECK (ciphertext_bytes > 0)
);

CREATE TABLE fa_workspace_key_envelope (
    id                     uuid        PRIMARY KEY,
    workspace_id           uuid        NOT NULL,
    created_by_account_id  uuid        NOT NULL,
    envelope_type          text        NOT NULL,
    key_version            integer     NOT NULL,
    kdf                    text        NOT NULL,
    kdf_iterations         integer     NOT NULL,
    kdf_salt               text        NOT NULL,
    cipher                 text        NOT NULL,
    ciphertext             text        NOT NULL,
    nonce                  text        NOT NULL,
    aad                    text,
    label                  text,
    created_at             timestamptz NOT NULL DEFAULT now(),
    revoked_at             timestamptz,
    CONSTRAINT fk_fa_key_envelope_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_fa_key_envelope_account
        FOREIGN KEY (created_by_account_id) REFERENCES fa_account (id) ON DELETE RESTRICT,
    CONSTRAINT ck_fa_key_envelope_type CHECK (envelope_type IN ('RECOVERY')),
    CONSTRAINT ck_fa_key_envelope_key_version CHECK (key_version > 0),
    CONSTRAINT ck_fa_key_envelope_kdf CHECK (kdf IN ('PBKDF2-HMAC-SHA256')),
    CONSTRAINT ck_fa_key_envelope_iterations
        CHECK (kdf_iterations BETWEEN 100000 AND 2000000),
    CONSTRAINT ck_fa_key_envelope_salt
        CHECK (char_length(kdf_salt) BETWEEN 1 AND 512),
    CONSTRAINT ck_fa_key_envelope_cipher CHECK (cipher IN ('AES-256-GCM')),
    CONSTRAINT ck_fa_key_envelope_ciphertext
        CHECK (char_length(ciphertext) BETWEEN 1 AND 16384),
    CONSTRAINT ck_fa_key_envelope_nonce
        CHECK (char_length(nonce) BETWEEN 1 AND 64),
    CONSTRAINT ck_fa_key_envelope_aad
        CHECK (aad IS NULL OR char_length(aad) <= 512),
    CONSTRAINT ck_fa_key_envelope_label
        CHECK (label IS NULL OR char_length(label) <= 120)
);
CREATE INDEX idx_fa_key_envelope_version
    ON fa_workspace_key_envelope (workspace_id, key_version, revoked_at);

CREATE TABLE fa_storage_quota (
    workspace_id  uuid        PRIMARY KEY,
    used_bytes    bigint      NOT NULL DEFAULT 0,
    quota_bytes   bigint      NOT NULL,
    revision      bigint      NOT NULL DEFAULT 1,
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT fk_fa_storage_quota_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT ck_fa_storage_quota_used CHECK (used_bytes >= 0),
    CONSTRAINT ck_fa_storage_quota_limit CHECK (quota_bytes > 0),
    CONSTRAINT ck_fa_storage_quota_revision CHECK (revision >= 1)
);

CREATE TABLE fa_backup_retention_policy (
    workspace_id  uuid        PRIMARY KEY,
    max_versions  integer     NOT NULL DEFAULT 10,
    max_bytes     bigint      NOT NULL DEFAULT 1073741824,
    keep_days     integer     NOT NULL DEFAULT 90,
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT fk_fa_retention_policy_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT ck_fa_retention_policy_versions CHECK (max_versions BETWEEN 1 AND 200),
    CONSTRAINT ck_fa_retention_policy_bytes CHECK (max_bytes > 0),
    CONSTRAINT ck_fa_retention_policy_days CHECK (keep_days BETWEEN 1 AND 3650)
);

CREATE TABLE fa_backup_deletion_task (
    id             uuid        PRIMARY KEY,
    backup_id      uuid,
    workspace_id   uuid        NOT NULL,
    object_key     text,
    reason         text        NOT NULL,
    state          text        NOT NULL DEFAULT 'PENDING',
    attempts       integer     NOT NULL DEFAULT 0,
    next_retry_at  timestamptz NOT NULL DEFAULT now(),
    last_error     text,
    created_at     timestamptz NOT NULL DEFAULT now(),
    completed_at   timestamptz,
    CONSTRAINT fk_fa_backup_deletion_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT ck_fa_backup_deletion_reason
        CHECK (reason IN ('USER_DELETE', 'RETENTION', 'ACCOUNT_DELETE', 'WORKSPACE_DELETE', 'ORPHAN_CLEANUP')),
    CONSTRAINT ck_fa_backup_deletion_state
        CHECK (state IN ('PENDING', 'RUNNING', 'DONE', 'FAILED')),
    CONSTRAINT ck_fa_backup_deletion_attempts CHECK (attempts >= 0),
    CONSTRAINT ck_fa_backup_deletion_error
        CHECK (last_error IS NULL OR char_length(last_error) <= 300)
);
CREATE INDEX idx_fa_backup_deletion_pending
    ON fa_backup_deletion_task (next_retry_at)
    WHERE state = 'PENDING';
