package application.identity;

import storage.identity.IdentityDatabase;
import storage.identity.IdentityStorageException;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 本地工作区/账号/设备/迁移/授权的注册表，落地在独立 identity.db。
 *
 * <p>只管理“身份与目录边界”，不读写任何业务表；业务数据由各工作区自己的
 * fitness_analyzer.db 承载。因此不同账号的隔离不依赖 DEFAULT_PROFILE_ID。</p>
 */
public final class WorkspaceRegistry {

    public record MigrationRecord(String id, String sourceDir, String targetWorkspaceId,
                                  String status, Integer sourceSchema, Integer targetSchema,
                                  String sourceDbSha256, String targetDbSha256,
                                  String startedAt, String finishedAt, String error,
                                  String detailsJson) {
        public static final String STATUS_RUNNING = "RUNNING";
        public static final String STATUS_VERIFIED = "VERIFIED";
        public static final String STATUS_FAILED = "FAILED";
        public static final String STATUS_ROLLED_BACK = "ROLLED_BACK";
    }

    // ------------------------------------------------ 云账号归属原子操作错误码

    /** 工作区已绑定其他云账号；显式绑定不会自动解绑，必须通过归属转移 API 处理。 */
    public static final String CODE_WORKSPACE_BOUND_TO_OTHER = "WORKSPACE_BOUND_TO_OTHER";
    /** 工作区不存在。 */
    public static final String CODE_WORKSPACE_NOT_FOUND = "WORKSPACE_NOT_FOUND";
    /** 账号不存在。 */
    public static final String CODE_ACCOUNT_NOT_FOUND = "ACCOUNT_NOT_FOUND";
    /** 目标账号不是 CLOUD 账号。 */
    public static final String CODE_ACCOUNT_NOT_CLOUD = "ACCOUNT_NOT_CLOUD";
    /** 工作区尚未通过校验（VERIFIED），不能建立/转移归属。 */
    public static final String CODE_WORKSPACE_NOT_VERIFIED = "WORKSPACE_NOT_VERIFIED";
    /** 当前工作区没有可解除/可转移的云账号绑定。 */
    public static final String CODE_NOT_BOUND = "NOT_BOUND";
    /** 历史数据中工作区绑定了多个云账号，无法安全自动处理。 */
    public static final String CODE_AMBIGUOUS_CLOUD_ACCOUNT = "AMBIGUOUS_CLOUD_ACCOUNT";
    /** 并发写事务争用；失败方未写入任何状态，可刷新后重试。 */
    public static final String CODE_CONCURRENT_BINDING_CONFLICT = "CONCURRENT_BINDING_CONFLICT";
    /** 本地身份库读写失败；事务已回滚。 */
    public static final String CODE_IDENTITY_ERROR = "IDENTITY_ERROR";

    /**
     * 云账号归属原子操作结果。
     *
     * <p>{@code code == null} 表示成功；{@code previousOwner} 在解绑/转移成功时是原所有者，
     * 在 {@link #CODE_WORKSPACE_BOUND_TO_OTHER} 冲突时是阻止操作的现所有者；{@code changed}
     * 表示本次是否真正修改了绑定/角色（幂等成功时为 false）。</p>
     */
    public record CloudOwnershipOutcome(String code, AccountIdentity previousOwner,
                                        AccountIdentity owner, boolean changed) {

        public boolean success() {
            return code == null;
        }

        static CloudOwnershipOutcome success(AccountIdentity previousOwner, AccountIdentity owner,
                                             boolean changed) {
            return new CloudOwnershipOutcome(null, previousOwner, owner, changed);
        }

        static CloudOwnershipOutcome failure(String code, AccountIdentity owner) {
            return new CloudOwnershipOutcome(code, owner, null, false);
        }
    }

    public static final String WORKSPACE_STATE_PROVISIONING = LocalWorkspace.STATE_PROVISIONING;
    public static final String WORKSPACE_STATE_MIGRATING = LocalWorkspace.STATE_MIGRATING;
    public static final String WORKSPACE_STATE_VERIFIED = LocalWorkspace.STATE_VERIFIED;
    public static final String WORKSPACE_STATE_FAILED = LocalWorkspace.STATE_FAILED;
    public static final String WORKSPACE_STATE_ARCHIVED = LocalWorkspace.STATE_ARCHIVED;

    /**
     * @deprecated 3.4-B A：ACTIVE 已由 {@link #WORKSPACE_STATE_VERIFIED} 取代；保留常量仅为兼容。
     */
    @Deprecated
    public static final String WORKSPACE_STATE_ACTIVE = WORKSPACE_STATE_VERIFIED;

    private final IdentityDatabase database;
    private final Path rootDir;
    private final Path workspacesRoot;

    public WorkspaceRegistry(IdentityDatabase database, Path rootDir) {
        if (database == null) {
            throw new IllegalArgumentException("IdentityDatabase 不能为 null");
        }
        if (rootDir == null) {
            throw new IllegalArgumentException("数据根目录不能为 null");
        }
        this.database = database;
        this.rootDir = rootDir.toAbsolutePath().normalize();
        this.workspacesRoot = this.rootDir.resolve("workspaces");
    }

    public IdentityDatabase database() {
        return database;
    }

    public Path rootDir() {
        return rootDir;
    }

    public Path workspacesRoot() {
        return workspacesRoot;
    }

    /** 列出全部已登记工作区；目录字段越界的异常行会被跳过，避免把读写引到数据根之外。 */
    public List<LocalWorkspace> listWorkspaces() {
        List<LocalWorkspace> result = new ArrayList<>();
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, display_name, directory, state, created_at, last_opened_at, "
                             + "business_schema_version, created_by_account_id FROM workspace "
                             + "ORDER BY created_at, id");
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                try {
                    result.add(readWorkspace(rs));
                } catch (RuntimeException invalid) {
                    util.AppLog.warn("跳过目录边界非法的历史工作区记录：" + invalid.getMessage());
                }
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取工作区列表失败", e);
        }
        return result;
    }

    /** 可用于选择/激活的工作区：只有 {@link LocalWorkspace#STATE_VERIFIED}。 */
    public List<LocalWorkspace> listActiveWorkspaces() {
        List<LocalWorkspace> result = new ArrayList<>();
        for (LocalWorkspace workspace : listWorkspaces()) {
            if (workspace.verified()) {
                result.add(workspace);
            }
        }
        return result;
    }

    /** 语义化别名：只返回 VERIFIED 工作区。 */
    public List<LocalWorkspace> listVerifiedWorkspaces() {
        return listActiveWorkspaces();
    }

    public Optional<LocalWorkspace> findWorkspace(String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, display_name, directory, state, created_at, last_opened_at, "
                             + "business_schema_version, created_by_account_id FROM workspace WHERE id = ?")) {
            statement.setString(1, workspaceId.trim());
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                try {
                    return Optional.of(readWorkspace(rs));
                } catch (RuntimeException invalid) {
                    util.AppLog.warn("拒绝目录边界非法的工作区记录：" + invalid.getMessage());
                    return Optional.empty();
                }
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取工作区失败：" + workspaceId, e);
        }
    }

    public Optional<LocalWorkspace> findByDirectory(Path directory) {
        if (directory == null) {
            return Optional.empty();
        }
        Path normalized = directory.toAbsolutePath().normalize();
        for (LocalWorkspace workspace : listWorkspaces()) {
            if (workspace.directory().toAbsolutePath().normalize().equals(normalized)) {
                return Optional.of(workspace);
            }
        }
        return Optional.empty();
    }

    public LocalWorkspace createWorkspace(String displayName, String createdByAccountId) {
        return createWorkspace(displayName, createdByAccountId, null);
    }

    /**
     * 新建工作区。
     *
     * <p>生命周期起点为 {@link LocalWorkspace#STATE_PROVISIONING}：目录与登记先落盘，
     * 完成“空业务库 + integrity_check”首次初始化后由
     * {@link WorkspaceBootstrap#createDefaultWorkspace} 转为 VERIFIED；普通调用方不得直接把
     * PROVISIONING 工作区当作可用工作区。</p>
     */
    public synchronized LocalWorkspace createWorkspace(String displayName, String createdByAccountId,
                                                       String directoryName) {
        String name = displayName == null || displayName.isBlank() ? "本地工作区" : displayName.trim();
        String id = "ws-" + UUID.randomUUID();
        String dirName = directoryName == null || directoryName.isBlank() ? id : directoryName.trim();
        Path directory;
        try {
            directory = WorkspacePaths.createWorkspaceDirectory(rootDir, dirName);
        } catch (java.io.IOException e) {
            throw new IdentityRuntimeException("创建工作区目录失败：" + dirName, e);
        } catch (IllegalArgumentException e) {
            throw e;
        }
        String storedDirectory = directory.getFileName().toString();
        String now = Instant.now().toString();
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO workspace(id, display_name, directory, state, created_at, "
                            + "business_schema_version, created_by_account_id) VALUES (?,?,?,?,?,?,?)")) {
                statement.setString(1, id);
                statement.setString(2, name);
                statement.setString(3, storedDirectory);
                statement.setString(4, WORKSPACE_STATE_PROVISIONING);
                statement.setString(5, now);
                statement.setInt(6, 0);
                statement.setString(7, emptyToNull(createdByAccountId));
                statement.executeUpdate();
            }
            return null;
        }, "创建本地工作区失败");
        return findWorkspace(id).orElseThrow();
    }

    /**
     * 登记一个已存在的孤儿工作区目录。
     *
     * <p>目录必须位于 {@code root/workspaces} 下且不是符号链接；登记后仍是 PROVISIONING，
     * 由调用方（启动收养流程）完成 integrity_check / user_version 校验后再转 VERIFIED 或 FAILED。</p>
     */
    public synchronized LocalWorkspace adoptWorkspace(Path directory, String displayName) {
        Path normalized = WorkspacePaths.requireExistingWorkspaceDirectory(rootDir, directory);
        Optional<LocalWorkspace> existing = findByDirectory(normalized);
        if (existing.isPresent()) {
            return existing.get();
        }
        String id = "ws-" + UUID.randomUUID();
        String dirName = WorkspacePaths.relativeDirectoryName(rootDir, normalized);
        String name = displayName == null || displayName.isBlank() ? dirName : displayName.trim();
        String now = Instant.now().toString();
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO workspace(id, display_name, directory, state, created_at, "
                            + "business_schema_version) VALUES (?,?,?,?,?,?)")) {
                statement.setString(1, id);
                statement.setString(2, name);
                statement.setString(3, dirName);
                statement.setString(4, WORKSPACE_STATE_PROVISIONING);
                statement.setString(5, now);
                statement.setInt(6, 0);
                statement.executeUpdate();
            }
            return null;
        }, "登记工作区失败");
        return findWorkspace(id).orElseThrow();
    }

    public void renameWorkspace(String workspaceId, String displayName) {
        String name = displayName == null ? "" : displayName.trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("工作区名称不能为空");
        }
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE workspace SET display_name = ? WHERE id = ?")) {
                statement.setString(1, name);
                statement.setString(2, workspaceId);
                if (statement.executeUpdate() == 0) {
                    throw new IdentityRuntimeException("工作区不存在：" + workspaceId);
                }
            }
            return null;
        }, "重命名工作区失败");
    }

    /** 用户显式归档；归档后不再出现在可选工作区列表，若它是当前工作区会同步清空 active 指针。 */
    public void archiveWorkspace(String workspaceId) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE workspace SET state = ? WHERE id = ?")) {
                statement.setString(1, WORKSPACE_STATE_ARCHIVED);
                statement.setString(2, workspaceId);
                statement.executeUpdate();
            }
            return null;
        }, "归档工作区失败");
        clearActiveWorkspaceIf(workspaceId);
        logEvent("WORKSPACE_ARCHIVED", null, workspaceId, null);
    }

    /** 更新工作区生命周期状态；非 VERIFIED 状态会自动清空指向它的 active 指针。 */
    public void setWorkspaceState(String workspaceId, String state) {
        String normalized = requireState(state);
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE workspace SET state = ? WHERE id = ?")) {
                statement.setString(1, normalized);
                statement.setString(2, workspaceId);
                if (statement.executeUpdate() == 0) {
                    throw new IdentityRuntimeException("工作区不存在：" + workspaceId);
                }
            }
            return null;
        }, "更新工作区状态失败：" + workspaceId);
        if (!WORKSPACE_STATE_VERIFIED.equals(normalized)) {
            clearActiveWorkspaceIf(workspaceId);
        }
    }

    /** 标 VERIFIED（首次初始化/迁移/启动复核通过后调用），并回写业务 schema 版本。 */
    public void markWorkspaceVerified(String workspaceId, int businessSchemaVersion) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE workspace SET state = ?, business_schema_version = ? WHERE id = ?")) {
                statement.setString(1, WORKSPACE_STATE_VERIFIED);
                statement.setInt(2, businessSchemaVersion);
                statement.setString(3, workspaceId);
                if (statement.executeUpdate() == 0) {
                    throw new IdentityRuntimeException("工作区不存在：" + workspaceId);
                }
            }
            return null;
        }, "标记工作区校验通过失败：" + workspaceId);
    }

    /** 标 MIGRATING：迁移开始后、完成校验前的工作区不得被激活。 */
    public void markWorkspaceMigrating(String workspaceId) {
        setWorkspaceState(workspaceId, WORKSPACE_STATE_MIGRATING);
    }

    /** 标 FAILED：创建/迁移/完整性校验失败；目录保留供排障，active 指针同步清空。 */
    public void markWorkspaceFailed(String workspaceId, String reason) {
        setWorkspaceState(workspaceId, WORKSPACE_STATE_FAILED);
        logEvent("WORKSPACE_FAILED", null, workspaceId, reason);
    }

    /** 清空“当前工作区”指针（例如上次 active 指向未验证/缺失目录）。 */
    public void clearActiveWorkspace() {
        deleteMeta("active_workspace_id");
    }

    /** 当前本地账号指针（identity_meta.active_account_id）。 */
    public Optional<String> activeAccountId() {
        String id = meta("active_account_id");
        return id == null || id.isBlank() ? Optional.empty() : Optional.of(id);
    }

    /** 当前本地账号；只接受存在且 ACTIVE 的 LOCAL 账号。 */
    public Optional<AccountIdentity> activeAccount() {
        return activeAccountId().flatMap(this::findAccount)
                .filter(account -> account.local()
                        && AccountIdentity.STATUS_ACTIVE.equalsIgnoreCase(account.status()));
    }

    /** 记录当前本地账号；传 null/空串表示清空。 */
    public void setActiveAccount(String accountId) {
        if (accountId == null || accountId.isBlank()) {
            clearActiveAccount();
            return;
        }
        AccountIdentity account = findAccount(accountId)
                .orElseThrow(() -> new IllegalArgumentException("账号不存在：" + accountId));
        if (!account.local()) {
            throw new IllegalArgumentException("只有本地账号可以作为 active_account_id：" + accountId);
        }
        setMeta("active_account_id", account.id());
    }

    public void clearActiveAccount() {
        deleteMeta("active_account_id");
    }

    /**
     * 工作区可恢复的本地账号：优先 active_account_id（且必须绑定该工作区），
     * 否则仅当该工作区有唯一 LOCAL 绑定账号时返回它；多账号绑定或无绑定返回 empty。
     */
    public Optional<AccountIdentity> localAccountForWorkspace(String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()) {
            return Optional.empty();
        }
        List<AccountIdentity> bound = new ArrayList<>();
        for (AccountIdentity account : listAccountsForWorkspace(workspaceId)) {
            if (account.local() && AccountIdentity.STATUS_ACTIVE.equalsIgnoreCase(account.status())) {
                bound.add(account);
            }
        }
        Optional<AccountIdentity> active = activeAccount();
        if (active.isPresent()) {
            boolean stillBound = bound.stream().anyMatch(account -> account.id().equals(active.get().id()));
            if (stillBound) {
                return active;
            }
        }
        return bound.size() == 1 ? Optional.of(bound.get(0)) : Optional.empty();
    }

    private void clearActiveWorkspaceIf(String workspaceId) {
        if (workspaceId == null) {
            return;
        }
        String activeId = meta("active_workspace_id");
        if (workspaceId.equals(activeId)) {
            deleteMeta("active_workspace_id");
        }
    }

    private static String requireState(String state) {
        if (state == null) {
            throw new IllegalArgumentException("工作区状态不能为 null");
        }
        String normalized = state.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case LocalWorkspace.STATE_PROVISIONING, LocalWorkspace.STATE_MIGRATING,
                 LocalWorkspace.STATE_VERIFIED, LocalWorkspace.STATE_FAILED,
                 LocalWorkspace.STATE_ARCHIVED -> normalized;
            default -> throw new IllegalArgumentException("未知工作区状态：" + state);
        };
    }

    public void touchWorkspaceOpened(String workspaceId) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE workspace SET last_opened_at = ? WHERE id = ?")) {
                statement.setString(1, Instant.now().toString());
                statement.setString(2, workspaceId);
                statement.executeUpdate();
            }
            return null;
        }, "更新工作区打开时间失败");
    }

    public void updateBusinessSchemaVersion(String workspaceId, int version) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE workspace SET business_schema_version = ? WHERE id = ?")) {
                statement.setInt(1, version);
                statement.setString(2, workspaceId);
                statement.executeUpdate();
            }
            return null;
        }, "更新工作区业务版本失败");
    }

    /** 当前工作区；只认 VERIFIED（未验证/失败/归档/目录越界一律视为没有当前工作区）。 */
    public Optional<LocalWorkspace> activeWorkspace() {
        String id = meta("active_workspace_id");
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return findWorkspace(id).filter(LocalWorkspace::verified);
    }

    /** 设置当前工作区；只有 VERIFIED 且目录存在/位于 workspaces 下的工作区可以设置。 */
    public void setActiveWorkspace(String workspaceId) {
        LocalWorkspace workspace = findWorkspace(workspaceId)
                .orElseThrow(() -> new IllegalArgumentException("工作区不存在：" + workspaceId));
        if (!workspace.verified()) {
            throw new IllegalArgumentException("工作区尚未通过校验（state=" + workspace.state()
                    + "），不能设为当前工作区：" + workspaceId);
        }
        try {
            WorkspacePaths.requireExistingWorkspaceDirectory(rootDir, workspace.directory());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("工作区目录不可用，不能设为当前工作区："
                    + invalid.getMessage(), invalid);
        }
        setMeta("active_workspace_id", workspace.id());
        touchWorkspaceOpened(workspace.id());
    }

    public AccountIdentity createLocalAccount(String displayName) {
        String name = displayName == null || displayName.isBlank() ? "本机用户" : displayName.trim();
        return createAccount(AccountIdentity.KIND_LOCAL, name, null, null, null);
    }

    public AccountIdentity createAccount(String kind, String displayName, String email,
                                         String externalSubject, String issuer) {
        String id = "acc-" + UUID.randomUUID();
        String now = Instant.now().toString();
        String normalizedKind = kind == null ? AccountIdentity.KIND_LOCAL : kind.trim().toUpperCase();
        String name = displayName == null || displayName.isBlank() ? "本机用户" : displayName.trim();
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO account(id, kind, display_name, email, status, created_at, "
                            + "updated_at, last_login_at, external_subject, issuer) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?)")) {
                statement.setString(1, id);
                statement.setString(2, normalizedKind);
                statement.setString(3, name);
                statement.setString(4, emptyToNull(email));
                statement.setString(5, AccountIdentity.STATUS_ACTIVE);
                statement.setString(6, now);
                statement.setString(7, now);
                statement.setString(8, now);
                statement.setString(9, emptyToNull(externalSubject));
                statement.setString(10, emptyToNull(issuer));
                statement.executeUpdate();
            }
            return null;
        }, "创建账号失败");
        return findAccount(id).orElseThrow();
    }

    public Optional<AccountIdentity> findAccount(String accountId) {
        if (accountId == null || accountId.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, kind, display_name, email, status, created_at, updated_at, "
                             + "last_login_at, external_subject, issuer FROM account WHERE id = ?")) {
            statement.setString(1, accountId.trim());
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(readAccount(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取账号失败：" + accountId, e);
        }
    }

    public List<AccountIdentity> listAccounts() {
        List<AccountIdentity> result = new ArrayList<>();
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, kind, display_name, email, status, created_at, updated_at, "
                             + "last_login_at, external_subject, issuer FROM account "
                             + "ORDER BY created_at, id");
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                result.add(readAccount(rs));
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取账号列表失败", e);
        }
        return result;
    }

    public void touchAccountLogin(String accountId) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE account SET last_login_at = ?, updated_at = ? WHERE id = ?")) {
                String now = Instant.now().toString();
                statement.setString(1, now);
                statement.setString(2, now);
                statement.setString(3, accountId);
                statement.executeUpdate();
            }
            return null;
        }, "更新账号登录时间失败");
    }

    /**
     * 低层绑定写入（LOCAL 账号 / 历史数据兼容路径）。
     *
     * <p>不检查“一个工作区最多一个 CLOUD owner”，也不写 CLOUD 归属审计；CLOUD 账号的绑定必须
     * 使用 {@link #bindCloudAccountOwner(String, String)}（单事务 + 唯一 owner 复查 + 审计同事务）。
     * 本方法保留供本地账号绑定与历史歧义数据构造/迁移使用。</p>
     */
    public void bind(String accountId, String workspaceId, String role) {
        String normalizedRole = role == null || role.isBlank() ? "OWNER" : role.trim();
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO account_workspace_binding(account_id, workspace_id, role, bound_at) "
                            + "VALUES (?,?,?,?) ON CONFLICT(account_id, workspace_id) DO UPDATE SET role = excluded.role")) {
                statement.setString(1, accountId);
                statement.setString(2, workspaceId);
                statement.setString(3, normalizedRole);
                statement.setString(4, Instant.now().toString());
                statement.executeUpdate();
            }
            return null;
        }, "绑定账号与工作区失败");
    }

    /**
     * 低层解绑写入（LOCAL 账号 / 历史数据兼容路径）。
     *
     * <p>不写 CLOUD 归属审计；CLOUD 账号解绑必须使用
     * {@link #unbindCloudAccountOwner(String, String)}（单事务 + 审计同事务）。</p>
     */
    public void unbind(String accountId, String workspaceId) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM account_workspace_binding WHERE account_id = ? AND workspace_id = ?")) {
                statement.setString(1, accountId);
                statement.setString(2, workspaceId);
                statement.executeUpdate();
            }
            return null;
        }, "解除账号工作区绑定失败");
    }

    /**
     * 原子绑定云账号为工作区唯一 CLOUD owner（单 {@code BEGIN IMMEDIATE} 事务）。
     *
     * <p>事务内重新检查工作区/账号状态与现有 CLOUD owner：</p>
     * <ul>
     *   <li>未绑定 → 绑定，审计事件与绑定同事务提交；</li>
     *   <li>同一账号 → 幂等成功（changed=false，不重复写审计）；</li>
     *   <li>已绑定其他账号 → 返回 {@link #CODE_WORKSPACE_BOUND_TO_OTHER} 并携带现 owner，
     *       <b>绝不自动解绑</b>；</li>
     *   <li>历史多绑定 → {@link #CODE_AMBIGUOUS_CLOUD_ACCOUNT}；</li>
     *   <li>并发争用/存储失败 → 稳定错误码，事务回滚，不留下半成品。</li>
     * </ul>
     */
    public CloudOwnershipOutcome bindCloudAccountOwner(String accountId, String workspaceId) {
        try {
            return database.inImmediateTransaction(connection -> {
                WorkspaceRow workspace = requireWorkspaceRow(connection, workspaceId);
                if (workspace == null) {
                    return CloudOwnershipOutcome.failure(CODE_WORKSPACE_NOT_FOUND, null);
                }
                if (!WORKSPACE_STATE_VERIFIED.equalsIgnoreCase(workspace.state())) {
                    return CloudOwnershipOutcome.failure(CODE_WORKSPACE_NOT_VERIFIED, null);
                }
                AccountIdentity account = accountRow(connection, accountId);
                if (account == null) {
                    return CloudOwnershipOutcome.failure(CODE_ACCOUNT_NOT_FOUND, null);
                }
                if (!account.cloud()) {
                    return CloudOwnershipOutcome.failure(CODE_ACCOUNT_NOT_CLOUD, null);
                }
                try (var check = connection.prepareStatement(
                        "SELECT owner_account_id FROM cloud_workspace_ownership WHERE workspace_id=?")) {
                    check.setString(1,workspaceId);
                    try (var rs = check.executeQuery()) {
                        if (rs.next() && !accountId.equals(rs.getString(1))) {
                            return CloudOwnershipOutcome.failure("CLOUD_OWNERSHIP_TRANSFER_UNAVAILABLE", null);
                        }
                    }
                }
                List<AccountIdentity> owners = cloudOwners(connection, workspace.id());
                if (owners.size() > 1) {
                    return CloudOwnershipOutcome.failure(CODE_AMBIGUOUS_CLOUD_ACCOUNT, null);
                }
                if (owners.size() == 1) {
                    AccountIdentity current = owners.get(0);
                    if (!current.id().equals(account.id())) {
                        return CloudOwnershipOutcome.failure(CODE_WORKSPACE_BOUND_TO_OTHER, current);
                    }
                    boolean roleChanged = ensureOwnerRole(connection, account.id(), workspace.id());
                    if (roleChanged) {
                        insertEvent(connection, "CLOUD_ACCOUNT_BIND", account.id(), workspace.id(),
                                "role=OWNER");
                    }
                    return CloudOwnershipOutcome.success(current, account, roleChanged);
                }
                insertBinding(connection, account.id(), workspace.id(), "OWNER");
                insertEvent(connection, "CLOUD_ACCOUNT_BIND", account.id(), workspace.id(), null);
                return CloudOwnershipOutcome.success(null, account, true);
            }, "绑定云账号归属失败");
        } catch (IdentityDatabase.ConcurrentTransactionException busy) {
            return CloudOwnershipOutcome.failure(CODE_CONCURRENT_BINDING_CONFLICT, null);
        } catch (IdentityStorageException storageFailure) {
            return CloudOwnershipOutcome.failure(CODE_IDENTITY_ERROR, null);
        }
    }

    /**
     * 原子解除指定云账号与指定工作区的绑定；只影响目标工作区。
     *
     * <p>解绑审计事件与删除同事务提交。未绑定返回 {@link #CODE_NOT_BOUND}；
     * 其它工作区的绑定、工作区数据与云端数据都不受影响。</p>
     */
    public CloudOwnershipOutcome unbindCloudAccountOwner(String accountId, String workspaceId) {
        try {
            return database.inImmediateTransaction(connection -> {
                WorkspaceRow workspace = requireWorkspaceRow(connection, workspaceId);
                if (workspace == null) {
                    return CloudOwnershipOutcome.failure(CODE_WORKSPACE_NOT_FOUND, null);
                }
                AccountIdentity account = accountRow(connection, accountId);
                if (account == null) {
                    return CloudOwnershipOutcome.failure(CODE_ACCOUNT_NOT_FOUND, null);
                }
                if (!account.cloud()) {
                    return CloudOwnershipOutcome.failure(CODE_ACCOUNT_NOT_CLOUD, null);
                }
                int removed = deleteBinding(connection, account.id(), workspace.id());
                if (removed == 0) {
                    return CloudOwnershipOutcome.failure(CODE_NOT_BOUND, account);
                }
                insertEvent(connection, "CLOUD_ACCOUNT_UNBIND", account.id(), workspace.id(), "explicit");
                return CloudOwnershipOutcome.success(account, null, true);
            }, "解除云账号归属失败");
        } catch (IdentityDatabase.ConcurrentTransactionException busy) {
            return CloudOwnershipOutcome.failure(CODE_CONCURRENT_BINDING_CONFLICT, null);
        } catch (IdentityStorageException storageFailure) {
            return CloudOwnershipOutcome.failure(CODE_IDENTITY_ERROR, null);
        }
    }

    /**
     * 原子把工作区归属从现 CLOUD owner 转移给新账号（单 {@code BEGIN IMMEDIATE} 事务）。
     *
     * <p>与登录/绑定/工作区切换完全分离：只有本方法会改变已存在的工作区归属。
     * 事务内重新检查“恰好一个 CLOUD owner”：0 个返回 {@link #CODE_NOT_BOUND}，多个返回
     * {@link #CODE_AMBIGUOUS_CLOUD_ACCOUNT}，同账号幂等成功；无法安全转移时保留原归属、
     * 不写任何半成品。转移审计事件（含 from/to 账号 id）与归属变更同事务提交。</p>
     */
    public CloudOwnershipOutcome transferCloudAccountOwnership(String workspaceId, String newAccountId) {
        try {
            return database.inImmediateTransaction(connection -> {
                WorkspaceRow workspace = requireWorkspaceRow(connection, workspaceId);
                if (workspace == null) {
                    return CloudOwnershipOutcome.failure(CODE_WORKSPACE_NOT_FOUND, null);
                }
                if (!WORKSPACE_STATE_VERIFIED.equalsIgnoreCase(workspace.state())) {
                    return CloudOwnershipOutcome.failure(CODE_WORKSPACE_NOT_VERIFIED, null);
                }
                AccountIdentity target = accountRow(connection, newAccountId);
                if (target == null) {
                    return CloudOwnershipOutcome.failure(CODE_ACCOUNT_NOT_FOUND, null);
                }
                if (!target.cloud()) {
                    return CloudOwnershipOutcome.failure(CODE_ACCOUNT_NOT_CLOUD, null);
                }
                List<AccountIdentity> owners = cloudOwners(connection, workspace.id());
                // No server-side transfer transaction or original-owner authorization exists.
                // A confirmation by the incoming account cannot authorize a change of owner.
                if (owners.size() == 1 && !owners.get(0).id().equals(newAccountId)) {
                    return CloudOwnershipOutcome.failure("OWNER_AUTHORIZATION_REQUIRED", owners.get(0));
                }
                if (owners.isEmpty()) {
                    return CloudOwnershipOutcome.failure(CODE_NOT_BOUND, null);
                }
                if (owners.size() > 1) {
                    return CloudOwnershipOutcome.failure(CODE_AMBIGUOUS_CLOUD_ACCOUNT, null);
                }
                AccountIdentity current = owners.get(0);
                if (current.id().equals(target.id())) {
                    boolean roleChanged = ensureOwnerRole(connection, target.id(), workspace.id());
                    if (roleChanged) {
                        insertEvent(connection, "CLOUD_WORKSPACE_OWNERSHIP_TRANSFER", target.id(),
                                workspace.id(), transferDetail(current.id(), target.id(), true));
                    }
                    return CloudOwnershipOutcome.success(current, target, roleChanged);
                }
                int removed = deleteBinding(connection, current.id(), workspace.id());
                if (removed != 1) {
                    // 事务内复查后仍不是唯一一行：按并发变更处理，回滚且保留原归属。
                    throw new IdentityStorageException(
                            "工作区云账号归属在事务内发生变化，已保留原归属：" + workspace.id());
                }
                insertBinding(connection, target.id(), workspace.id(), "OWNER");
                insertEvent(connection, "CLOUD_WORKSPACE_OWNERSHIP_TRANSFER", target.id(),
                        workspace.id(), transferDetail(current.id(), target.id(), false));
                return CloudOwnershipOutcome.success(current, target, true);
            }, "转移工作区归属失败");
        } catch (IdentityDatabase.ConcurrentTransactionException busy) {
            return CloudOwnershipOutcome.failure(CODE_CONCURRENT_BINDING_CONFLICT, null);
        } catch (IdentityStorageException storageFailure) {
            return CloudOwnershipOutcome.failure(CODE_IDENTITY_ERROR, null);
        }
    }

    /** 工作区当前绑定的 CLOUD 账号（只读；0/1/N，N 表示历史数据歧义）。 */
    public void recordCloudOwnership(String workspaceId, String accountId, String remoteId) {
        database.inImmediateTransaction(connection -> {
            try (var insert = connection.prepareStatement("""
                    INSERT INTO cloud_workspace_ownership(workspace_id,owner_account_id,remote_workspace_id)
                    VALUES(?,?,?) ON CONFLICT(workspace_id) DO UPDATE SET
                    remote_workspace_id=excluded.remote_workspace_id,state='REGISTERED'
                    WHERE owner_account_id=excluded.owner_account_id
                    """)) {
                insert.setString(1,workspaceId); insert.setString(2,accountId); insert.setString(3,remoteId);
                if(insert.executeUpdate()!=1) throw new IllegalStateException("Cloud ownership conflict");
            }
            insertEvent(connection,"CLOUD_WORKSPACE_BIND",accountId,workspaceId,null);
            return null;
        },"记录云端工作区归属失败");
    }

    public List<AccountIdentity> cloudAccountOwners(String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()) {
            return List.of();
        }
        try (Connection connection = database.getConnection()) {
            return List.copyOf(cloudOwners(connection, workspaceId.trim()));
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取工作区云账号归属失败：" + workspaceId, e);
        }
    }

    private static String transferDetail(String fromAccountId, String toAccountId, boolean roleFix) {
        String detail = "from=" + fromAccountId + ",to=" + toAccountId;
        return roleFix ? detail + ",role=OWNER" : detail;
    }

    private record WorkspaceRow(String id, String state) {
    }

    public List<LocalWorkspace> listWorkspacesForAccount(String accountId) {
        List<LocalWorkspace> result = new ArrayList<>();
        Map<String, LocalWorkspace> byId = new LinkedHashMap<>();
        for (LocalWorkspace workspace : listWorkspaces()) {
            byId.put(workspace.id(), workspace);
        }
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT workspace_id FROM account_workspace_binding WHERE account_id = ?")) {
            statement.setString(1, accountId);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    LocalWorkspace workspace = byId.get(rs.getString(1));
                    if (workspace != null) {
                        result.add(workspace);
                    }
                }
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取账号工作区绑定失败", e);
        }
        return result;
    }

    public List<AccountIdentity> listAccountsForWorkspace(String workspaceId) {
        List<AccountIdentity> result = new ArrayList<>();
        Map<String, AccountIdentity> byId = new LinkedHashMap<>();
        for (AccountIdentity account : listAccounts()) {
            byId.put(account.id(), account);
        }
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT account_id FROM account_workspace_binding WHERE workspace_id = ?")) {
            statement.setString(1, workspaceId);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    AccountIdentity account = byId.get(rs.getString(1));
                    if (account != null) {
                        result.add(account);
                    }
                }
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取工作区账号绑定失败", e);
        }
        return result;
    }

    public DeviceIdentity registerDevice(String accountId, String workspaceId, String name,
                                         String platform) {
        String id = "dev-" + UUID.randomUUID();
        String deviceName = name == null || name.isBlank() ? "本机设备" : name.trim();
        String now = Instant.now().toString();
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO device_identity(id, account_id, workspace_id, name, platform, "
                            + "created_at, last_seen_at, revoked) VALUES (?,?,?,?,?,?,?,0)")) {
                statement.setString(1, id);
                statement.setString(2, emptyToNull(accountId));
                statement.setString(3, workspaceId);
                statement.setString(4, deviceName);
                statement.setString(5, emptyToNull(platform));
                statement.setString(6, now);
                statement.setString(7, now);
                statement.executeUpdate();
            }
            return null;
        }, "登记设备失败");
        return listDevices(workspaceId).stream().filter(device -> device.id().equals(id))
                .findFirst().orElseThrow();
    }

    public List<DeviceIdentity> listDevices(String workspaceId) {
        List<DeviceIdentity> result = new ArrayList<>();
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, account_id, workspace_id, name, platform, created_at, "
                             + "last_seen_at, revoked FROM device_identity WHERE workspace_id = ? "
                             + "ORDER BY created_at, id")) {
            statement.setString(1, workspaceId);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    result.add(new DeviceIdentity(rs.getString("id"), rs.getString("account_id"),
                            rs.getString("workspace_id"), rs.getString("name"),
                            rs.getString("platform"), rs.getString("created_at"),
                            rs.getString("last_seen_at"), rs.getInt("revoked") != 0));
                }
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取设备列表失败", e);
        }
        return result;
    }

    public void revokeDevice(String deviceId) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE device_identity SET revoked = 1 WHERE id = ?")) {
                statement.setString(1, deviceId);
                statement.executeUpdate();
            }
            return null;
        }, "注销设备失败");
    }

    public void grantEntitlement(String workspaceId, String accountId, String feature,
                                 String status, String source) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO entitlement(id, account_id, workspace_id, feature, status, source, "
                            + "granted_at) VALUES (?,?,?,?,?,?,?) "
                            + "ON CONFLICT(workspace_id, feature) DO UPDATE SET account_id = excluded.account_id, "
                            + "status = excluded.status, source = excluded.source, granted_at = excluded.granted_at")) {
                statement.setString(1, "ent-" + UUID.randomUUID());
                statement.setString(2, emptyToNull(accountId));
                statement.setString(3, workspaceId);
                statement.setString(4, feature);
                statement.setString(5, status);
                statement.setString(6, source);
                statement.setString(7, Instant.now().toString());
                statement.executeUpdate();
            }
            return null;
        }, "写入功能授权失败");
    }

    public List<Entitlement> listEntitlements(String workspaceId) {
        List<Entitlement> result = new ArrayList<>();
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, workspace_id, account_id, feature, status, source, granted_at, "
                             + "expires_at FROM entitlement WHERE workspace_id = ? ORDER BY feature")) {
            statement.setString(1, workspaceId);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    result.add(new Entitlement(rs.getString("id"), rs.getString("workspace_id"),
                            rs.getString("account_id"), rs.getString("feature"),
                            rs.getString("status"), rs.getString("source"),
                            rs.getString("granted_at"), rs.getString("expires_at")));
                }
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取功能授权失败", e);
        }
        return result;
    }

    public MigrationRecord createMigration(String sourceDir, String targetWorkspaceId) {
        String id = "mig-" + UUID.randomUUID();
        String now = Instant.now().toString();
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO workspace_migration(id, source_dir, target_workspace_id, status, "
                            + "started_at) VALUES (?,?,?,?,?)")) {
                statement.setString(1, id);
                statement.setString(2, sourceDir);
                statement.setString(3, emptyToNull(targetWorkspaceId));
                statement.setString(4, MigrationRecord.STATUS_RUNNING);
                statement.setString(5, now);
                statement.executeUpdate();
            }
            return null;
        }, "创建迁移记录失败");
        return findMigration(id).orElseThrow();
    }

    public void updateMigration(String migrationId, String status, Integer sourceSchema,
                                Integer targetSchema, String sourceSha, String targetSha,
                                String error, String detailsJson) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE workspace_migration SET status = ?, source_schema = ?, target_schema = ?, "
                            + "source_db_sha256 = ?, target_db_sha256 = ?, finished_at = ?, error = ?, "
                            + "details_json = ? WHERE id = ?")) {
                statement.setString(1, status);
                if (sourceSchema == null) {
                    statement.setNull(2, java.sql.Types.INTEGER);
                } else {
                    statement.setInt(2, sourceSchema);
                }
                if (targetSchema == null) {
                    statement.setNull(3, java.sql.Types.INTEGER);
                } else {
                    statement.setInt(3, targetSchema);
                }
                statement.setString(4, emptyToNull(sourceSha));
                statement.setString(5, emptyToNull(targetSha));
                statement.setString(6, Instant.now().toString());
                statement.setString(7, emptyToNull(error));
                statement.setString(8, emptyToNull(detailsJson));
                statement.setString(9, migrationId);
                statement.executeUpdate();
            }
            return null;
        }, "更新迁移记录失败");
    }

    public Optional<MigrationRecord> findMigration(String migrationId) {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, source_dir, target_workspace_id, status, source_schema, target_schema, "
                             + "source_db_sha256, target_db_sha256, started_at, finished_at, error, "
                             + "details_json FROM workspace_migration WHERE id = ?")) {
            statement.setString(1, migrationId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(readMigration(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取迁移记录失败", e);
        }
    }

    public Optional<MigrationRecord> findLatestMigration(String sourceDir) {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, source_dir, target_workspace_id, status, source_schema, target_schema, "
                             + "source_db_sha256, target_db_sha256, started_at, finished_at, error, "
                             + "details_json FROM workspace_migration WHERE source_dir = ? "
                             + "ORDER BY started_at DESC LIMIT 1")) {
            statement.setString(1, sourceDir);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(readMigration(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取最新迁移记录失败", e);
        }
    }

    public List<MigrationRecord> listMigrations() {
        List<MigrationRecord> result = new ArrayList<>();
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, source_dir, target_workspace_id, status, source_schema, target_schema, "
                             + "source_db_sha256, target_db_sha256, started_at, finished_at, error, "
                             + "details_json FROM workspace_migration ORDER BY started_at DESC");
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                result.add(readMigration(rs));
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取迁移记录失败", e);
        }
        return result;
    }

    public void logEvent(String eventType, String accountId, String workspaceId, String detail) {
        database.inTransaction(connection -> {
            insertEvent(connection, eventType, accountId, workspaceId, detail);
            return null;
        }, "记录身份事件失败");
    }

    private static WorkspaceRow requireWorkspaceRow(Connection connection, String workspaceId)
            throws SQLException {
        if (workspaceId == null || workspaceId.isBlank()) {
            return null;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id, state FROM workspace WHERE id = ?")) {
            statement.setString(1, workspaceId.trim());
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? new WorkspaceRow(rs.getString("id"), rs.getString("state")) : null;
            }
        }
    }

    private static AccountIdentity accountRow(Connection connection, String accountId)
            throws SQLException {
        if (accountId == null || accountId.isBlank()) {
            return null;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id, kind, display_name, email, status, created_at, updated_at, "
                        + "last_login_at, external_subject, issuer FROM account WHERE id = ?")) {
            statement.setString(1, accountId.trim());
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? readAccount(rs) : null;
            }
        }
    }

    private static List<AccountIdentity> cloudOwners(Connection connection, String workspaceId)
            throws SQLException {
        List<AccountIdentity> owners = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT a.id, a.kind, a.display_name, a.email, a.status, a.created_at, a.updated_at, "
                        + "a.last_login_at, a.external_subject, a.issuer "
                        + "FROM account a JOIN account_workspace_binding b ON b.account_id = a.id "
                        + "WHERE b.workspace_id = ? AND UPPER(a.kind) = ? "
                        + "ORDER BY b.bound_at, a.id")) {
            statement.setString(1, workspaceId);
            statement.setString(2, AccountIdentity.KIND_CLOUD);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    owners.add(readAccount(rs));
                }
            }
        }
        return owners;
    }

    private static void insertBinding(Connection connection, String accountId, String workspaceId,
                                      String role) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO account_workspace_binding(account_id, workspace_id, role, bound_at) "
                        + "VALUES (?,?,?,?)")) {
            statement.setString(1, accountId);
            statement.setString(2, workspaceId);
            statement.setString(3, role);
            statement.setString(4, Instant.now().toString());
            statement.executeUpdate();
        }
    }

    private static boolean ensureOwnerRole(Connection connection, String accountId, String workspaceId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE account_workspace_binding SET role = 'OWNER' "
                        + "WHERE account_id = ? AND workspace_id = ? AND role <> 'OWNER'")) {
            statement.setString(1, accountId);
            statement.setString(2, workspaceId);
            return statement.executeUpdate() > 0;
        }
    }

    private static int deleteBinding(Connection connection, String accountId, String workspaceId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM account_workspace_binding WHERE account_id = ? AND workspace_id = ?")) {
            statement.setString(1, accountId);
            statement.setString(2, workspaceId);
            return statement.executeUpdate();
        }
    }

    private static void insertEvent(Connection connection, String eventType, String accountId,
                                    String workspaceId, String detail) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO identity_event(id, occurred_at, event_type, account_id, workspace_id, detail) "
                        + "VALUES (?,?,?,?,?,?)")) {
            statement.setString(1, "evt-" + UUID.randomUUID());
            statement.setString(2, Instant.now().toString());
            statement.setString(3, eventType);
            statement.setString(4, emptyToNull(accountId));
            statement.setString(5, emptyToNull(workspaceId));
            statement.setString(6, emptyToNull(detail));
            statement.executeUpdate();
        }
    }

    private LocalWorkspace readWorkspace(ResultSet rs) throws SQLException {
        Path directory = WorkspacePaths.resolveWorkspaceDirectory(rootDir, rs.getString("directory"));
        return new LocalWorkspace(rs.getString("id"), rs.getString("display_name"), directory,
                rs.getString("state"), rs.getString("created_at"), rs.getString("last_opened_at"),
                rs.getInt("business_schema_version"), rs.getString("created_by_account_id"));
    }

    private static AccountIdentity readAccount(ResultSet rs) throws SQLException {
        return new AccountIdentity(rs.getString("id"), rs.getString("kind"),
                rs.getString("display_name"), rs.getString("email"), rs.getString("status"),
                rs.getString("created_at"), rs.getString("updated_at"), rs.getString("last_login_at"),
                rs.getString("external_subject"), rs.getString("issuer"));
    }

    private static MigrationRecord readMigration(ResultSet rs) throws SQLException {
        int sourceSchema = rs.getInt("source_schema");
        Integer source = rs.wasNull() ? null : sourceSchema;
        int targetSchema = rs.getInt("target_schema");
        Integer target = rs.wasNull() ? null : targetSchema;
        return new MigrationRecord(rs.getString("id"), rs.getString("source_dir"),
                rs.getString("target_workspace_id"), rs.getString("status"), source, target,
                rs.getString("source_db_sha256"), rs.getString("target_db_sha256"),
                rs.getString("started_at"), rs.getString("finished_at"), rs.getString("error"),
                rs.getString("details_json"));
    }

    private String meta(String key) {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT meta_value FROM identity_meta WHERE meta_key = ?")) {
            statement.setString(1, key);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new IdentityRuntimeException("读取身份元数据失败：" + key, e);
        }
    }

    private void setMeta(String key, String value) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO identity_meta(meta_key, meta_value) VALUES (?,?) "
                            + "ON CONFLICT(meta_key) DO UPDATE SET meta_value = excluded.meta_value")) {
                statement.setString(1, key);
                statement.setString(2, value);
                statement.executeUpdate();
            }
            return null;
        }, "写入身份元数据失败：" + key);
    }

    private void deleteMeta(String key) {
        database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM identity_meta WHERE meta_key = ?")) {
                statement.setString(1, key);
                statement.executeUpdate();
            }
            return null;
        }, "删除身份元数据失败：" + key);
    }

    private static String emptyToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static final class IdentityRuntimeException extends RuntimeException {
        public IdentityRuntimeException(String message) {
            super(message);
        }

        public IdentityRuntimeException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
