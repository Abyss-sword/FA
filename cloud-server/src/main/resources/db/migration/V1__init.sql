-- ============================================================================
-- FitnessAnalyzer cloud-server MVP schema (PostgreSQL 16+)
-- Version: V1
--
-- Scope: FA account (server-generated id), OIDC identity link, workspace binding,
-- workspace membership, device registration/revocation, entitlements, audit events.
--
-- Privacy/security rules:
--   * No health/business data is stored here (no workout/diet/body/photo content).
--   * Identity comes only from validated JWT (issuer + subject); request body
--     accountId/role/workspaceId are never used as identity by the application.
--   * workspace_id is a resource identifier; every query is additionally scoped by
--     an ACTIVE membership row (see service layer).
--   * Audit events are append-only at the application layer; detail is sanitized.
-- ============================================================================

CREATE TABLE fa_account (
    id                uuid        PRIMARY KEY,
    email             text,
    display_name      text        NOT NULL DEFAULT '',
    status            text        NOT NULL DEFAULT 'ACTIVE',
    locale            text,
    timezone          text,
    revision          bigint      NOT NULL DEFAULT 1,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    deleted_at        timestamptz,
    CONSTRAINT ck_fa_account_status
        CHECK (status IN ('ACTIVE', 'DISABLED', 'DELETED')),
    CONSTRAINT ck_fa_account_revision CHECK (revision >= 1),
    CONSTRAINT ck_fa_account_email_len
        CHECK (email IS NULL OR char_length(email) <= 320),
    CONSTRAINT ck_fa_account_display_len
        CHECK (char_length(display_name) <= 200),
    CONSTRAINT ck_fa_account_locale_len
        CHECK (locale IS NULL OR char_length(locale) <= 35),
    CONSTRAINT ck_fa_account_timezone_len
        CHECK (timezone IS NULL OR char_length(timezone) <= 64)
);
CREATE INDEX idx_fa_account_status ON fa_account (status, created_at DESC);

CREATE TABLE fa_identity_link (
    id                 uuid        PRIMARY KEY,
    account_id         uuid        NOT NULL,
    issuer             text        NOT NULL,
    subject            text        NOT NULL,
    email_at_provider  text,
    last_login_at      timestamptz,
    revoked_at         timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    deleted_at         timestamptz,
    CONSTRAINT fk_fa_identity_link_account
        FOREIGN KEY (account_id) REFERENCES fa_account (id) ON DELETE RESTRICT,
    CONSTRAINT ux_fa_identity_link_issuer_subject UNIQUE (issuer, subject),
    CONSTRAINT ck_fa_identity_link_issuer_len
        CHECK (char_length(issuer) BETWEEN 1 AND 2048),
    CONSTRAINT ck_fa_identity_link_subject_len
        CHECK (char_length(subject) BETWEEN 1 AND 512)
);
CREATE INDEX idx_fa_identity_link_account
    ON fa_identity_link (account_id, created_at DESC);

CREATE TABLE fa_workspace (
    id                   uuid        PRIMARY KEY,
    client_workspace_id  text        NOT NULL,
    owner_account_id     uuid        NOT NULL,
    display_name         text        NOT NULL,
    schema_version       integer     NOT NULL,
    state                text        NOT NULL DEFAULT 'ACTIVE',
    revision             bigint      NOT NULL DEFAULT 1,
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now(),
    deleted_at           timestamptz,
    CONSTRAINT fk_fa_workspace_owner
        FOREIGN KEY (owner_account_id) REFERENCES fa_account (id) ON DELETE RESTRICT,
    CONSTRAINT ux_fa_workspace_client_workspace_id UNIQUE (client_workspace_id),
    CONSTRAINT ck_fa_workspace_state
        CHECK (state IN ('ACTIVE', 'UNBOUND', 'DELETED')),
    CONSTRAINT ck_fa_workspace_revision CHECK (revision >= 1),
    CONSTRAINT ck_fa_workspace_schema_version
        CHECK (schema_version BETWEEN 1 AND 10000),
    CONSTRAINT ck_fa_workspace_client_id_len
        CHECK (char_length(client_workspace_id) BETWEEN 1 AND 200),
    CONSTRAINT ck_fa_workspace_display_len
        CHECK (char_length(display_name) BETWEEN 1 AND 200)
);
CREATE INDEX idx_fa_workspace_owner
    ON fa_workspace (owner_account_id, created_at DESC);
CREATE INDEX idx_fa_workspace_state
    ON fa_workspace (state, updated_at DESC);

CREATE TABLE fa_workspace_membership (
    id            uuid        PRIMARY KEY,
    workspace_id  uuid        NOT NULL,
    account_id    uuid        NOT NULL,
    role          text        NOT NULL,
    state         text        NOT NULL DEFAULT 'ACTIVE',
    revoked_at    timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    deleted_at    timestamptz,
    CONSTRAINT fk_fa_membership_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_fa_membership_account
        FOREIGN KEY (account_id) REFERENCES fa_account (id) ON DELETE RESTRICT,
    CONSTRAINT ck_fa_membership_role
        CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER', 'VIEWER')),
    CONSTRAINT ck_fa_membership_state
        CHECK (state IN ('ACTIVE', 'SUSPENDED', 'REVOKED'))
);
CREATE UNIQUE INDEX ux_fa_membership_workspace_account
    ON fa_workspace_membership (workspace_id, account_id)
    WHERE deleted_at IS NULL;
CREATE INDEX idx_fa_membership_account
    ON fa_workspace_membership (account_id, state, updated_at DESC);
CREATE INDEX idx_fa_membership_workspace
    ON fa_workspace_membership (workspace_id, role, state);

CREATE TABLE fa_device (
    id            uuid        PRIMARY KEY,
    workspace_id  uuid        NOT NULL,
    account_id    uuid        NOT NULL,
    name          text        NOT NULL,
    platform      text        NOT NULL,
    state         text        NOT NULL DEFAULT 'ACTIVE',
    revision      bigint      NOT NULL DEFAULT 1,
    revoked_at    timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    deleted_at    timestamptz,
    CONSTRAINT fk_fa_device_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_fa_device_account
        FOREIGN KEY (account_id) REFERENCES fa_account (id) ON DELETE RESTRICT,
    CONSTRAINT ck_fa_device_platform
        CHECK (platform IN ('WINDOWS', 'MACOS', 'LINUX', 'ANDROID', 'IOS', 'BROWSER', 'OTHER')),
    CONSTRAINT ck_fa_device_state
        CHECK (state IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT ck_fa_device_revision CHECK (revision >= 1),
    CONSTRAINT ck_fa_device_name_len
        CHECK (char_length(name) BETWEEN 1 AND 120)
);
CREATE INDEX idx_fa_device_workspace
    ON fa_device (workspace_id, state, created_at DESC);
CREATE INDEX idx_fa_device_account
    ON fa_device (account_id, created_at DESC);

CREATE TABLE fa_entitlement (
    id            uuid        PRIMARY KEY,
    workspace_id  uuid,
    account_id    uuid,
    feature       text        NOT NULL,
    status        text        NOT NULL,
    source        text        NOT NULL,
    revision      bigint      NOT NULL DEFAULT 1,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    deleted_at    timestamptz,
    CONSTRAINT fk_fa_entitlement_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_fa_entitlement_account
        FOREIGN KEY (account_id) REFERENCES fa_account (id) ON DELETE CASCADE,
    CONSTRAINT ck_fa_entitlement_scope
        CHECK ((workspace_id IS NOT NULL) <> (account_id IS NOT NULL)),
    CONSTRAINT ck_fa_entitlement_feature
        CHECK (feature IN ('local_core', 'local_agent', 'cloud_sync', 'cloud_backup')),
    CONSTRAINT ck_fa_entitlement_status
        CHECK (status IN ('ACTIVE', 'DISABLED', 'NOT_CONNECTED', 'EXPIRED')),
    CONSTRAINT ck_fa_entitlement_source
        CHECK (source IN ('LOCAL_DEFAULT', 'ADMIN', 'TRIAL', 'SUBSCRIPTION', 'GRANT', 'PROMO')),
    CONSTRAINT ck_fa_entitlement_revision CHECK (revision >= 1)
);
CREATE UNIQUE INDEX ux_fa_entitlement_workspace_feature
    ON fa_entitlement (workspace_id, feature)
    WHERE workspace_id IS NOT NULL AND deleted_at IS NULL;
CREATE UNIQUE INDEX ux_fa_entitlement_account_feature
    ON fa_entitlement (account_id, feature)
    WHERE account_id IS NOT NULL AND deleted_at IS NULL;
CREATE INDEX idx_fa_entitlement_workspace
    ON fa_entitlement (workspace_id, feature);

CREATE TABLE fa_audit_event (
    id                uuid        PRIMARY KEY,
    actor_account_id  uuid,
    action            text        NOT NULL,
    resource_type     text        NOT NULL,
    resource_id       text,
    workspace_id      uuid,
    outcome           text        NOT NULL,
    request_id        text,
    detail            jsonb       NOT NULL DEFAULT '{}'::jsonb,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    deleted_at        timestamptz,
    CONSTRAINT fk_fa_audit_actor
        FOREIGN KEY (actor_account_id) REFERENCES fa_account (id) ON DELETE SET NULL,
    CONSTRAINT fk_fa_audit_workspace
        FOREIGN KEY (workspace_id) REFERENCES fa_workspace (id) ON DELETE SET NULL,
    CONSTRAINT ck_fa_audit_outcome
        CHECK (outcome IN ('SUCCESS', 'DENIED', 'FAILURE')),
    CONSTRAINT ck_fa_audit_action_len
        CHECK (char_length(action) BETWEEN 1 AND 120),
    CONSTRAINT ck_fa_audit_resource_type_len
        CHECK (char_length(resource_type) BETWEEN 1 AND 64)
);
CREATE INDEX idx_fa_audit_actor_created
    ON fa_audit_event (actor_account_id, created_at DESC, id DESC);
CREATE INDEX idx_fa_audit_workspace_created
    ON fa_audit_event (workspace_id, created_at DESC);
CREATE INDEX idx_fa_audit_action
    ON fa_audit_event (action, created_at DESC);
