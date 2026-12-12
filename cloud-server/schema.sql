-- ============================================================================
-- FitnessAnalyzer 3.4 cloud-server 数据库基线（PostgreSQL 16）
--
-- 状态：设计交付物，未在真实实例执行，未部署。
-- 作用：账号/身份链接/设备/工作区/成员/权益/同步元数据/游标/审计/幂等。
--
-- 设计约束（必须与 docs/3.4_用户账号与云服务产品技术设计规范.md 一致）：
--   1. 不创建任何本地业务表明细（training_session/training_set/diet_entry/body_data/
--      agent_memory 等）；服务端只存身份、成员、权益、同步对象元数据与不透明密文块。
--   2. 服务端不保存明文数据密钥；workspace_key_envelope 只存设备公钥包裹后的密文。
--   3. 所有工作区相关表都带 workspace_id，查询必须带该键；MVP 不用 RLS，由仓储层强制。
--   4. 软删除用状态/时间戳；audit_event 只追加，运行角色不得 UPDATE/DELETE。
--   5. UUID 由应用生成；不依赖 pgcrypto/扩展（gen_random_uuid 如需可后续评估）。
--
-- 迁移说明：实现时由 Flyway 管理版本，本文件是“基线快照”（等价于 V1）；
-- 不直接在生产执行整份文件。所有 IF NOT EXISTS 仅为评审方便。
-- ============================================================================

BEGIN;

-- ----------------------------------------------------------------------------
-- 1. 账号
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS account (
    id                uuid        PRIMARY KEY,
    email             text,
    email_normalized  text        GENERATED ALWAYS AS (lower(btrim(NULLIF(email, '')))) STORED,
    display_name      text        NOT NULL DEFAULT '',
    status            text        NOT NULL DEFAULT 'ACTIVE',
    locale            text,
    timezone          text,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    last_login_at     timestamptz,
    deleted_at        timestamptz,
    revision          bigint      NOT NULL DEFAULT 1,
    CONSTRAINT ck_account_status
        CHECK (status IN ('ACTIVE', 'DISABLED', 'DELETED')),
    CONSTRAINT ck_account_revision
        CHECK (revision >= 1),
    CONSTRAINT ck_account_email_len
        CHECK (email IS NULL OR char_length(email) <= 320),
    CONSTRAINT ck_account_display_len
        CHECK (char_length(display_name) <= 200)
);

-- 同一规范化邮箱最多一个活跃账号（邮箱不用于身份合并，只防重复注册/邀请混乱）
CREATE UNIQUE INDEX IF NOT EXISTS ux_account_email_normalized
    ON account (email_normalized)
    WHERE email_normalized IS NOT NULL AND deleted_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_account_status
    ON account (status, created_at);

COMMENT ON TABLE account IS '云账号：登录/成员/权益主体，不拥有业务数据';
COMMENT ON COLUMN account.email_normalized IS 'lower(btrim(email)) 生成列，仅用于防重复注册，不用于账号合并';
COMMENT ON COLUMN account.revision IS '乐观并发版本；更新必须带 base_revision';

-- ----------------------------------------------------------------------------
-- 2. 身份提供方链接（OIDC issuer + subject -> account）
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS identity_provider_link (
    id                 uuid        PRIMARY KEY,
    account_id         uuid        NOT NULL,
    provider_id        text        NOT NULL,
    issuer             text        NOT NULL,
    subject            text        NOT NULL,
    email_at_provider  text,
    linked_at          timestamptz NOT NULL DEFAULT now(),
    last_login_at      timestamptz,
    revoked_at         timestamptz,
    CONSTRAINT fk_identity_provider_link_account
        FOREIGN KEY (account_id) REFERENCES account (id) ON DELETE RESTRICT,
    CONSTRAINT ck_identity_provider_link_issuer_len
        CHECK (char_length(issuer) BETWEEN 1 AND 2048),
    CONSTRAINT ck_identity_provider_link_subject_len
        CHECK (char_length(subject) BETWEEN 1 AND 512)
);

-- 同一 (issuer, subject) 只能映射一个活跃账号
CREATE UNIQUE INDEX IF NOT EXISTS ux_identity_provider_subject
    ON identity_provider_link (issuer, subject)
    WHERE revoked_at IS NULL;

-- 一个账号在同一 issuer 下最多一个活跃 subject（换 subject 需重新绑定）
CREATE UNIQUE INDEX IF NOT EXISTS ux_identity_provider_account_issuer
    ON identity_provider_link (account_id, issuer)
    WHERE revoked_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_identity_provider_account
    ON identity_provider_link (account_id, linked_at DESC);

COMMENT ON TABLE identity_provider_link IS '认证主体映射：OIDC (issuer, subject) 到 account；邮箱不参与身份键';
COMMENT ON COLUMN identity_provider_link.issuer IS '规范化 OIDC issuer，必须与发现文档一致';

-- ----------------------------------------------------------------------------
-- 3. 设备（安装实例/浏览器实例）
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS device (
    id              uuid        PRIMARY KEY,
    account_id      uuid        NOT NULL,
    installation_id text        NOT NULL,
    name            text        NOT NULL,
    platform        text        NOT NULL,
    app_version     text,
    public_key      text,
    key_algorithm   text,
    state           text        NOT NULL DEFAULT 'ACTIVE',
    created_at      timestamptz NOT NULL DEFAULT now(),
    last_seen_at    timestamptz,
    revoked_at      timestamptz,
    revision        bigint      NOT NULL DEFAULT 1,
    CONSTRAINT fk_device_account
        FOREIGN KEY (account_id) REFERENCES account (id) ON DELETE RESTRICT,
    CONSTRAINT ck_device_platform
        CHECK (platform IN ('WINDOWS', 'MACOS', 'LINUX', 'ANDROID', 'IOS', 'BROWSER', 'OTHER')),
    CONSTRAINT ck_device_state
        CHECK (state IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT ck_device_key_algorithm
        CHECK (key_algorithm IS NULL OR key_algorithm IN ('X25519', 'ED25519', 'P256')),
    CONSTRAINT ck_device_revision
        CHECK (revision >= 1),
    CONSTRAINT ck_device_names
        CHECK (char_length(name) BETWEEN 1 AND 120
               AND char_length(installation_id) BETWEEN 8 AND 128)
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_device_installation
    ON device (account_id, installation_id);

CREATE INDEX IF NOT EXISTS idx_device_account_state
    ON device (account_id, state, last_seen_at DESC);

COMMENT ON TABLE device IS '设备：安装实例/浏览器实例；不等于用户，不拥有数据';
COMMENT ON COLUMN device.installation_id IS '客户端生成、重装前稳定的安装实例 ID';
COMMENT ON COLUMN device.public_key IS 'base64url 设备公钥；服务端只用于包裹工作区数据密钥';

-- ----------------------------------------------------------------------------
-- 4. 工作区
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS workspace (
    id                    uuid        PRIMARY KEY,
    name                  text        NOT NULL,
    state                 text        NOT NULL DEFAULT 'ACTIVE',
    created_by_account_id uuid        NOT NULL,
    region                text        NOT NULL,
    revision              bigint      NOT NULL DEFAULT 1,
    sync_seq              bigint      NOT NULL DEFAULT 0,
    sync_epoch            integer     NOT NULL DEFAULT 1,
    quota_bytes           bigint      NOT NULL,
    used_bytes            bigint      NOT NULL DEFAULT 0,
    enc_key_version       integer     NOT NULL DEFAULT 1,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    last_activity_at      timestamptz,
    deleted_at            timestamptz,
    CONSTRAINT fk_workspace_created_by
        FOREIGN KEY (created_by_account_id) REFERENCES account (id) ON DELETE RESTRICT,
    CONSTRAINT ck_workspace_state
        CHECK (state IN ('ACTIVE', 'ARCHIVED', 'DELETED')),
    CONSTRAINT ck_workspace_revision
        CHECK (revision >= 1),
    CONSTRAINT ck_workspace_sync
        CHECK (sync_seq >= 0 AND sync_epoch >= 1 AND enc_key_version >= 1),
    CONSTRAINT ck_workspace_quota
        CHECK (quota_bytes > 0 AND used_bytes >= 0),
    CONSTRAINT ck_workspace_name
        CHECK (char_length(name) BETWEEN 1 AND 200),
    CONSTRAINT ck_workspace_region
        CHECK (char_length(region) BETWEEN 1 AND 32)
);

CREATE INDEX IF NOT EXISTS idx_workspace_state
    ON workspace (state, updated_at DESC);

CREATE INDEX IF NOT EXISTS idx_workspace_created_by
    ON workspace (created_by_account_id, created_at DESC);

COMMENT ON TABLE workspace IS '云工作区：同步与授权边界；不保存业务明细';
COMMENT ON COLUMN workspace.sync_seq IS '每工作区单调递增变更序号；同步写事务锁本行后递增';
COMMENT ON COLUMN workspace.sync_epoch IS '快照/重建纪元；变化时客户端旧快照失效';
COMMENT ON COLUMN workspace.used_bytes IS '已用存储字节；同步事务维护/定期重算';
COMMENT ON COLUMN workspace.enc_key_version IS '当前工作区数据密钥版本（E2E 信封引用）';

-- ----------------------------------------------------------------------------
-- 5. 工作区成员关系
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS workspace_membership (
    id                     uuid        PRIMARY KEY,
    workspace_id           uuid        NOT NULL,
    account_id             uuid,
    role                   text        NOT NULL,
    state                  text        NOT NULL DEFAULT 'INVITED',
    invited_email          text,
    invited_by_account_id  uuid,
    invite_token_hash      text,
    invite_expires_at      timestamptz,
    created_at             timestamptz NOT NULL DEFAULT now(),
    updated_at             timestamptz NOT NULL DEFAULT now(),
    accepted_at            timestamptz,
    revoked_at             timestamptz,
    revision               bigint      NOT NULL DEFAULT 1,
    CONSTRAINT fk_membership_workspace
        FOREIGN KEY (workspace_id) REFERENCES workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_membership_account
        FOREIGN KEY (account_id) REFERENCES account (id) ON DELETE RESTRICT,
    CONSTRAINT fk_membership_invited_by
        FOREIGN KEY (invited_by_account_id) REFERENCES account (id) ON DELETE SET NULL,
    CONSTRAINT ck_membership_role
        CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER', 'VIEWER')),
    CONSTRAINT ck_membership_state
        CHECK (state IN ('INVITED', 'ACTIVE', 'SUSPENDED', 'REVOKED')),
    CONSTRAINT ck_membership_revision
        CHECK (revision >= 1),
    CONSTRAINT ck_membership_invite
        CHECK (invite_token_hash IS NULL OR char_length(invite_token_hash) >= 32),
    CONSTRAINT ck_membership_target
        CHECK (state <> 'INVITED' OR account_id IS NOT NULL OR invited_email IS NOT NULL),
    CONSTRAINT ck_membership_account
        CHECK (state = 'INVITED' OR account_id IS NOT NULL),
    CONSTRAINT ck_membership_owner
        CHECK (role <> 'OWNER' OR account_id IS NOT NULL)
);

-- 一个账号在一个工作区最多一行（邮箱邀请阶段 account_id 可空，接受后回填）
CREATE UNIQUE INDEX IF NOT EXISTS ux_membership_workspace_account
    ON workspace_membership (workspace_id, account_id)
    WHERE account_id IS NOT NULL;

-- 同一工作区同一邮箱只能有一个待接受邀请
CREATE UNIQUE INDEX IF NOT EXISTS ux_membership_workspace_invite_email
    ON workspace_membership (workspace_id, lower(btrim(invited_email)))
    WHERE state = 'INVITED' AND invited_email IS NOT NULL;

-- 每个工作区最多一个 ACTIVE OWNER；至少一个由应用事务保证（见迁移/转让流程）
CREATE UNIQUE INDEX IF NOT EXISTS ux_membership_one_owner
    ON workspace_membership (workspace_id)
    WHERE role = 'OWNER' AND state = 'ACTIVE';

-- 邀请令牌哈希唯一；接受后置空，避免长期占用
CREATE UNIQUE INDEX IF NOT EXISTS ux_membership_invite_token
    ON workspace_membership (workspace_id, invite_token_hash)
    WHERE invite_token_hash IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_membership_account_state
    ON workspace_membership (account_id, state, updated_at DESC);

CREATE INDEX IF NOT EXISTS idx_membership_workspace_role
    ON workspace_membership (workspace_id, role, state);

COMMENT ON TABLE workspace_membership IS '账号与云工作区成员关系；服务端授权唯一依据';
COMMENT ON COLUMN workspace_membership.invite_token_hash IS '邀请令牌哈希；不存明文';
COMMENT ON COLUMN workspace_membership.role IS 'OWNER/ADMIN/MEMBER/VIEWER；每个工作区恰好一个 ACTIVE OWNER';

-- ----------------------------------------------------------------------------
-- 6. 设备-工作区授权
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS workspace_device (
    workspace_id  uuid        NOT NULL,
    device_id     uuid        NOT NULL,
    state         text        NOT NULL DEFAULT 'ACTIVE',
    bound_at      timestamptz NOT NULL DEFAULT now(),
    revoked_at    timestamptz,
    last_sync_at  timestamptz,
    CONSTRAINT pk_workspace_device
        PRIMARY KEY (workspace_id, device_id),
    CONSTRAINT fk_workspace_device_workspace
        FOREIGN KEY (workspace_id) REFERENCES workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_workspace_device_device
        FOREIGN KEY (device_id) REFERENCES device (id) ON DELETE CASCADE,
    CONSTRAINT ck_workspace_device_state
        CHECK (state IN ('ACTIVE', 'REVOKED'))
);

CREATE INDEX IF NOT EXISTS idx_workspace_device_device
    ON workspace_device (device_id, state);

COMMENT ON TABLE workspace_device IS '设备在某工作区的授权；撤销只停止同步，不删除数据';

-- ----------------------------------------------------------------------------
-- 7. 权益（账号级或工作区级，二选一）
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS entitlement (
    id              uuid        PRIMARY KEY,
    account_id      uuid,
    workspace_id    uuid,
    feature         text        NOT NULL,
    status          text        NOT NULL DEFAULT 'ACTIVE',
    source          text        NOT NULL,
    limits_json     jsonb       NOT NULL DEFAULT '{}'::jsonb,
    granted_at      timestamptz NOT NULL DEFAULT now(),
    expires_at      timestamptz,
    updated_at      timestamptz NOT NULL DEFAULT now(),
    revision        bigint      NOT NULL DEFAULT 1,
    CONSTRAINT fk_entitlement_account
        FOREIGN KEY (account_id) REFERENCES account (id) ON DELETE CASCADE,
    CONSTRAINT fk_entitlement_workspace
        FOREIGN KEY (workspace_id) REFERENCES workspace (id) ON DELETE CASCADE,
    CONSTRAINT ck_entitlement_scope
        CHECK ((account_id IS NOT NULL) <> (workspace_id IS NOT NULL)),
    CONSTRAINT ck_entitlement_feature
        CHECK (feature IN ('cloud_sync', 'cloud_backup', 'priority_support')),
    CONSTRAINT ck_entitlement_status
        CHECK (status IN ('ACTIVE', 'DISABLED', 'EXPIRED')),
    CONSTRAINT ck_entitlement_source
        CHECK (source IN ('TRIAL', 'SUBSCRIPTION', 'ADMIN', 'GRANT', 'PROMO')),
    CONSTRAINT ck_entitlement_revision
        CHECK (revision >= 1)
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_entitlement_account_feature
    ON entitlement (account_id, feature)
    WHERE account_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS ux_entitlement_workspace_feature
    ON entitlement (workspace_id, feature)
    WHERE workspace_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_entitlement_expires
    ON entitlement (status, expires_at);

COMMENT ON TABLE entitlement IS '功能权益：账号级或工作区级；云功能默认无权益，本地核心不受影响';
COMMENT ON COLUMN entitlement.limits_json IS '非敏感限制（配额/速率等）；禁止存健康数据';

-- ----------------------------------------------------------------------------
-- 8. 同步对象（元数据 + 不透明密文引用）
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sync_object (
    workspace_id          uuid        NOT NULL,
    object_type           text        NOT NULL,
    object_id             text        NOT NULL,
    server_revision       bigint      NOT NULL DEFAULT 1,
    content_hash          text,
    size_bytes            bigint      NOT NULL DEFAULT 0,
    blob_key              text,
    inline_payload        text,
    state                 text        NOT NULL DEFAULT 'ACTIVE',
    client_updated_at     timestamptz,
    server_updated_at     timestamptz NOT NULL DEFAULT now(),
    changed_by_device_id  uuid,
    deleted_at            timestamptz,
    created_at            timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_sync_object
        PRIMARY KEY (workspace_id, object_type, object_id),
    CONSTRAINT fk_sync_object_workspace
        FOREIGN KEY (workspace_id) REFERENCES workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_sync_object_device
        FOREIGN KEY (changed_by_device_id) REFERENCES device (id) ON DELETE SET NULL,
    CONSTRAINT ck_sync_object_type
        CHECK (object_type IN ('profile', 'plan', 'session', 'body', 'nutrition',
                               'photo_index', 'report', 'agent_memory', 'settings',
                               'workout_draft')),
    CONSTRAINT ck_sync_object_revision
        CHECK (server_revision >= 1 AND size_bytes >= 0),
    CONSTRAINT ck_sync_object_state
        CHECK (state IN ('ACTIVE', 'TOMBSTONE')),
    CONSTRAINT ck_sync_object_hash
        CHECK (content_hash IS NULL OR content_hash ~ '^sha256:[0-9a-f]{64}$'),
    CONSTRAINT ck_sync_object_payload
        CHECK (blob_key IS NULL OR inline_payload IS NULL),
    CONSTRAINT ck_sync_object_active_payload
        CHECK (state <> 'ACTIVE'
               OR (content_hash IS NOT NULL
                   AND (blob_key IS NOT NULL OR inline_payload IS NOT NULL)))
);

CREATE INDEX IF NOT EXISTS idx_sync_object_workspace_updated
    ON sync_object (workspace_id, server_updated_at DESC);

CREATE INDEX IF NOT EXISTS idx_sync_object_workspace_state
    ON sync_object (workspace_id, state);

COMMENT ON TABLE sync_object IS '同步对象元数据；payload 为客户端加密的不透明密文，服务端不可读';
COMMENT ON COLUMN sync_object.object_type IS '粗粒度域，不是本地数据库表名';
COMMENT ON COLUMN sync_object.inline_payload IS '小对象密文（base64）；与 blob_key 二选一';

-- ----------------------------------------------------------------------------
-- 9. 变更流（游标来源）
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sync_change (
    workspace_id          uuid        NOT NULL,
    seq                   bigint      NOT NULL,
    object_type           text        NOT NULL,
    object_id             text        NOT NULL,
    op                    text        NOT NULL,
    revision              bigint      NOT NULL,
    content_hash          text,
    size_bytes            bigint      NOT NULL DEFAULT 0,
    blob_key              text,
    changed_at            timestamptz NOT NULL DEFAULT now(),
    changed_by_device_id  uuid,
    CONSTRAINT pk_sync_change
        PRIMARY KEY (workspace_id, seq),
    CONSTRAINT fk_sync_change_workspace
        FOREIGN KEY (workspace_id) REFERENCES workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_sync_change_device
        FOREIGN KEY (changed_by_device_id) REFERENCES device (id) ON DELETE SET NULL,
    CONSTRAINT ck_sync_change_seq
        CHECK (seq >= 1 AND revision >= 1 AND size_bytes >= 0),
    CONSTRAINT ck_sync_change_op
        CHECK (op IN ('UPSERT', 'TOMBSTONE')),
    CONSTRAINT ck_sync_change_hash
        CHECK (content_hash IS NULL OR content_hash ~ '^sha256:[0-9a-f]{64}$')
);

CREATE INDEX IF NOT EXISTS idx_sync_change_changed_at
    ON sync_change (workspace_id, changed_at);

COMMENT ON TABLE sync_change IS '工作区变更流；客户端按 seq 拉取，游标只在本地提交后前进';
COMMENT ON COLUMN sync_change.seq IS '由 workspace.sync_seq 在同一同步写事务内递增分配';

-- ----------------------------------------------------------------------------
-- 10. 每设备游标
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sync_cursor (
    workspace_id  uuid        NOT NULL,
    device_id     uuid        NOT NULL,
    cursor        bigint      NOT NULL DEFAULT 0,
    acked_at      timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_sync_cursor
        PRIMARY KEY (workspace_id, device_id),
    CONSTRAINT fk_sync_cursor_workspace_device
        FOREIGN KEY (workspace_id, device_id)
        REFERENCES workspace_device (workspace_id, device_id) ON DELETE CASCADE,
    CONSTRAINT ck_sync_cursor_value
        CHECK (cursor >= 0)
);

COMMENT ON TABLE sync_cursor IS '每设备已确认的同步游标；只在本地事务提交后前进';

-- ----------------------------------------------------------------------------
-- 11. 大对象（密文块）上传会话
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS blob (
    id                    uuid        PRIMARY KEY,
    workspace_id          uuid        NOT NULL,
    sha256                text        NOT NULL,
    size_bytes            bigint      NOT NULL,
    object_key            text        NOT NULL,
    state                 text        NOT NULL DEFAULT 'PENDING',
    created_by_device_id  uuid,
    created_at            timestamptz NOT NULL DEFAULT now(),
    committed_at          timestamptz,
    expires_at            timestamptz,
    CONSTRAINT fk_blob_workspace
        FOREIGN KEY (workspace_id) REFERENCES workspace (id) ON DELETE CASCADE,
    CONSTRAINT fk_blob_device
        FOREIGN KEY (created_by_device_id) REFERENCES device (id) ON DELETE SET NULL,
    CONSTRAINT ck_blob_sha
        CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_blob_size
        CHECK (size_bytes > 0 AND size_bytes <= 2147483648),
    CONSTRAINT ck_blob_state
        CHECK (state IN ('PENDING', 'COMMITTED', 'DELETED')),
    CONSTRAINT ck_blob_object_key
        CHECK (char_length(object_key) BETWEEN 1 AND 1024)
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_blob_object_key
    ON blob (object_key);

CREATE INDEX IF NOT EXISTS idx_blob_workspace_state
    ON blob (workspace_id, state, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_blob_expires
    ON blob (state, expires_at);

COMMENT ON TABLE blob IS '大对象上传会话/密文块引用；服务端不解析内容';

-- ----------------------------------------------------------------------------
-- 12. 工作区数据密钥信封（目标 E2E）
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS workspace_key_envelope (
    workspace_id  uuid        NOT NULL,
    device_id     uuid        NOT NULL,
    key_version   integer     NOT NULL,
    wrapped_key   text        NOT NULL,
    algorithm     text        NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    revoked_at    timestamptz,
    CONSTRAINT pk_workspace_key_envelope
        PRIMARY KEY (workspace_id, device_id, key_version),
    CONSTRAINT fk_workspace_key_envelope_workspace_device
        FOREIGN KEY (workspace_id, device_id)
        REFERENCES workspace_device (workspace_id, device_id) ON DELETE CASCADE,
    CONSTRAINT ck_workspace_key_version
        CHECK (key_version >= 1),
    CONSTRAINT ck_workspace_key_algorithm
        CHECK (algorithm IN ('X25519-AES256-GCM', 'P256-AES256-GCM')),
    CONSTRAINT ck_workspace_key_wrapped
        CHECK (char_length(wrapped_key) BETWEEN 16 AND 8192)
);

CREATE INDEX IF NOT EXISTS idx_workspace_key_device
    ON workspace_key_envelope (device_id, workspace_id);

COMMENT ON TABLE workspace_key_envelope IS '设备公钥包裹的工作区数据密钥；服务端只存密文，不得持有明文密钥';

-- ----------------------------------------------------------------------------
-- 13. 审计事件（只追加）
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS audit_event (
    id                uuid        PRIMARY KEY,
    occurred_at       timestamptz NOT NULL DEFAULT now(),
    actor_type        text        NOT NULL,
    actor_account_id  uuid,
    actor_device_id   uuid,
    workspace_id      uuid,
    action            text        NOT NULL,
    target_type       text,
    target_id         text,
    outcome           text        NOT NULL,
    request_id        text,
    ip_hash           text,
    user_agent_hash   text,
    details           jsonb       NOT NULL DEFAULT '{}'::jsonb,
    CONSTRAINT ck_audit_actor_type
        CHECK (actor_type IN ('ACCOUNT', 'DEVICE', 'SYSTEM')),
    CONSTRAINT ck_audit_outcome
        CHECK (outcome IN ('SUCCESS', 'DENIED', 'ERROR')),
    CONSTRAINT ck_audit_action_len
        CHECK (char_length(action) BETWEEN 1 AND 128),
    CONSTRAINT ck_audit_details
        CHECK (jsonb_typeof(details) = 'object')
);

CREATE INDEX IF NOT EXISTS idx_audit_workspace_time
    ON audit_event (workspace_id, occurred_at DESC);

CREATE INDEX IF NOT EXISTS idx_audit_account_time
    ON audit_event (actor_account_id, occurred_at DESC);

CREATE INDEX IF NOT EXISTS idx_audit_action_time
    ON audit_event (action, occurred_at DESC);

COMMENT ON TABLE audit_event IS '审计事件：只追加；不存令牌/密码/邮箱明文/健康数据';
COMMENT ON COLUMN audit_event.ip_hash IS '哈希后的 IP（可轮换盐），不存原始 IP';

-- ----------------------------------------------------------------------------
-- 14. 幂等键
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS idempotency_key (
    account_id       uuid        NOT NULL,
    idempotency_key  text        NOT NULL,
    endpoint         text        NOT NULL,
    request_hash     text        NOT NULL,
    response_status  integer     NOT NULL,
    response_body    jsonb       NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now(),
    expires_at       timestamptz NOT NULL,
    CONSTRAINT pk_idempotency_key
        PRIMARY KEY (account_id, idempotency_key),
    CONSTRAINT fk_idempotency_key_account
        FOREIGN KEY (account_id) REFERENCES account (id) ON DELETE CASCADE,
    CONSTRAINT ck_idempotency_status
        CHECK (response_status BETWEEN 100 AND 599),
    CONSTRAINT ck_idempotency_key_len
        CHECK (char_length(idempotency_key) BETWEEN 8 AND 128),
    CONSTRAINT ck_idempotency_expiry
        CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS idx_idempotency_expires
    ON idempotency_key (expires_at);

COMMENT ON TABLE idempotency_key IS '创建/同步 POST 的幂等重放记录；默认 24 小时过期';

-- ----------------------------------------------------------------------------
-- 15. updated_at 触发器（统一维护，避免应用漏写）
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_account_updated_at ON account;
CREATE TRIGGER trg_account_updated_at
    BEFORE UPDATE ON account
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DROP TRIGGER IF EXISTS trg_workspace_updated_at ON workspace;
CREATE TRIGGER trg_workspace_updated_at
    BEFORE UPDATE ON workspace
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DROP TRIGGER IF EXISTS trg_membership_updated_at ON workspace_membership;
CREATE TRIGGER trg_membership_updated_at
    BEFORE UPDATE ON workspace_membership
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DROP TRIGGER IF EXISTS trg_device_updated_at ON device;
CREATE TRIGGER trg_device_updated_at
    BEFORE UPDATE ON device
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DROP TRIGGER IF EXISTS trg_entitlement_updated_at ON entitlement;
CREATE TRIGGER trg_entitlement_updated_at
    BEFORE UPDATE ON entitlement
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

DROP TRIGGER IF EXISTS trg_sync_cursor_updated_at ON sync_cursor;
CREATE TRIGGER trg_sync_cursor_updated_at
    BEFORE UPDATE ON sync_cursor
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- ----------------------------------------------------------------------------
-- 16. 运行角色权限（示意；实际角色名/环境由部署配置）
-- ----------------------------------------------------------------------------
-- 迁移角色（fa_migrator）拥有 DDL；运行角色（fa_app）只有 DML：
--   GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO fa_app;
--   REVOKE UPDATE, DELETE ON audit_event FROM fa_app;
--   GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO fa_app;
--   ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE
--       ON TABLES TO fa_app;
-- 生产禁止应用角色执行 DDL/TRUNCATE；审计导出到独立日志桶后再清理。

COMMIT;

-- ============================================================================
-- 设计说明（与规范 §8 对应）：
-- 1) 没有 training_session/training_set/diet_entry/body_data/agent_memory 等业务表；
--    服务端只保存 account/identity_provider_link/device/workspace/workspace_device/
--    workspace_membership/entitlement/sync_object/sync_change/sync_cursor/blob/
--    workspace_key_envelope/audit_event/idempotency_key。
-- 2) 同步写入流程：锁 workspace 行 -> 校验 base_revision -> 更新 sync_object ->
--    递增 workspace.sync_seq -> 插入 sync_change(seq) -> 更新 used_bytes；
--    同一事务提交，保证 seq 顺序 = 提交顺序。
-- 3) 所有权转让：锁 workspace 行 -> 原 OWNER 降级 -> 目标升为 OWNER；
--    部分唯一索引保证任意已提交状态最多一个 ACTIVE OWNER，应用事务保证至少一个。
-- 4) 工作区硬删除由软删 30 天后的清理任务执行：按 workspace_id 级联删除同步对象/
--    游标/设备授权/权益/密钥信封，并删除对象存储前缀；审计保留脱敏记录。
-- 5) 若未来需要 RLS，需引入会话级 tenant 上下文并单独 ADR；MVP 由仓储层强制
--    workspace_id 过滤并配套跨租户负向测试。
-- ============================================================================


-- ============================================================================
-- 附录：3.5-A V5 云备份实现契约（authoritative：src/main/resources/db/migration/V5__cloud_backup.sql）
--
-- 说明：以下 DDL 与 Flyway V5 完全对应（仅补 IF NOT EXISTS 便于评审）。实现表统一使用
-- fa_ 前缀；对象只保存客户端加密后的密文分块、服务端重建的公开清单与恢复密钥信封，
-- 不保存明文、恢复口令或数据密钥。V5 一经 Flyway 应用即不可修改（校验和锁定）。
-- ============================================================================

BEGIN;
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

CREATE TABLE IF NOT EXISTS fa_backup_manifest (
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
CREATE INDEX IF NOT EXISTS idx_fa_backup_manifest_list
    ON fa_backup_manifest (workspace_id, state, created_at DESC);

CREATE TABLE IF NOT EXISTS fa_backup_upload (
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
CREATE INDEX IF NOT EXISTS idx_fa_backup_upload_state
    ON fa_backup_upload (workspace_id, state, expires_at);

CREATE TABLE IF NOT EXISTS fa_backup_object (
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

CREATE TABLE IF NOT EXISTS fa_workspace_key_envelope (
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
CREATE INDEX IF NOT EXISTS idx_fa_key_envelope_version
    ON fa_workspace_key_envelope (workspace_id, key_version, revoked_at);

CREATE TABLE IF NOT EXISTS fa_storage_quota (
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

CREATE TABLE IF NOT EXISTS fa_backup_retention_policy (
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

CREATE TABLE IF NOT EXISTS fa_backup_deletion_task (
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
CREATE INDEX IF NOT EXISTS idx_fa_backup_deletion_pending
    ON fa_backup_deletion_task (next_retry_at)
    WHERE state = 'PENDING';

COMMIT;
