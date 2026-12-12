-- ============================================================================
-- FitnessAnalyzer cloud-server · 3.5-B Lite sync (V6)
-- Version: V6
--
-- Scope: opaque encrypted sync records, idempotent push receipts, per-device
-- pull cursors (ack) and sync device state.
--
-- Privacy/security rules:
--   * payload is an opaque client-encrypted string; the server never parses,
--     decrypts or derives plaintext from it (KEY_ENVELOPE included).
--   * The unique key includes content_sha256 so the same entity+revision with
--     different content is retained as two rows (conflict preservation).
--   * origin_device_id / device_id are the client's stable device uuid
--     (X-Device-Key), not the server fa_device.id.
-- ============================================================================

CREATE TABLE fa_sync_record (
    id                uuid        PRIMARY KEY,
    workspace_id      uuid        NOT NULL,
    entity_type       text        NOT NULL,
    entity_id         text        NOT NULL,
    revision          integer     NOT NULL,
    deleted           boolean     NOT NULL DEFAULT false,
    origin_device_id  uuid        NOT NULL,
    client_created_at timestamptz,
    payload           text        NOT NULL,
    content_sha256    text        NOT NULL,
    server_seq        bigint      GENERATED ALWAYS AS IDENTITY,
    stored_at         timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT fk_fa_sync_record_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT ux_fa_sync_record_content
        UNIQUE (workspace_id, entity_type, entity_id, revision, content_sha256),
    CONSTRAINT ck_fa_sync_record_type
        CHECK (entity_type IN ('SCHEDULE', 'SESSION', 'KEY_ENVELOPE', 'SYNC_CONFLICT')),
    CONSTRAINT ck_fa_sync_record_entity_len
        CHECK (char_length(entity_id) BETWEEN 1 AND 200),
    CONSTRAINT ck_fa_sync_record_revision
        CHECK (revision BETWEEN 1 AND 1000000),
    CONSTRAINT ck_fa_sync_record_sha
        CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_fa_sync_record_payload
        CHECK (char_length(payload) <= 262144)
);
CREATE INDEX idx_fa_sync_record_workspace_seq
    ON fa_sync_record (workspace_id, server_seq);

CREATE TABLE fa_sync_receipt (
    workspace_id   uuid        NOT NULL,
    device_id      uuid        NOT NULL,
    receipt_id     uuid        NOT NULL,
    request_sha256 text        NOT NULL,
    response_json  text        NOT NULL,
    created_at     timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_fa_sync_receipt PRIMARY KEY (workspace_id, device_id, receipt_id),
    CONSTRAINT fk_fa_sync_receipt_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT ck_fa_sync_receipt_sha
        CHECK (request_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_fa_sync_receipt_response_len
        CHECK (char_length(response_json) BETWEEN 1 AND 1048576)
);

CREATE TABLE fa_sync_device_state (
    workspace_id  uuid        NOT NULL,
    device_id     uuid        NOT NULL,
    last_ack_seq  bigint      NOT NULL DEFAULT 0,
    last_sync_at  timestamptz,
    CONSTRAINT pk_fa_sync_device_state PRIMARY KEY (workspace_id, device_id),
    CONSTRAINT fk_fa_sync_device_state_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT ck_fa_sync_device_state_ack CHECK (last_ack_seq >= 0)
);
