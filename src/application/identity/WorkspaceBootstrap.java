package application.identity;

import storage.identity.IdentityDatabase;
import util.StoragePaths;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 启动时的工作区准备：身份库 → 中断迁移恢复 → 孤儿收养 → 选择当前工作区 → 激活业务目录。
 *
 * <p>3.4-B A 起工作区有明确生命周期（PROVISIONING/MIGRATING/VERIFIED/FAILED/ARCHIVED）：</p>
 * <ul>
 *   <li>只有 VERIFIED 工作区能出现在可选列表、被 active 指针引用或被激活；</li>
 *   <li>上次进程中断留下的 RUNNING 迁移记录会被 reconcile 标 FAILED，其目标工作区同步失败；</li>
 *   <li>MIGRATING/PROVISIONING 的未验证工作区不会被选为当前工作区；</li>
 *   <li>旧库存在且没有 VERIFIED 迁移记录时重新迁移（每次新工作区目录，旧半成品保留排障）；</li>
 *   <li>激活时重新校验目标目录边界与业务库 integrity/user_version，失败即标 FAILED。</li>
 * </ul>
 *
 * <p>该流程必须在业务 {@code Database.initialize()} 之前执行；失败时不删除任何旧数据，
 * 允许以 LEGACY_COMPAT 模式继续使用原数据目录（仅作过渡），下次启动重试迁移。</p>
 */
public final class WorkspaceBootstrap {

    public record Result(Path rootDir, WorkspaceRegistry registry, LocalWorkspace activeWorkspace,
                         boolean firstRun, boolean migrated, boolean legacyFallback,
                         String message, WorkspaceRegistry.MigrationRecord migration) {
    }

    private WorkspaceBootstrap() {
    }

    public static Result prepare(Path rootDir) {
        return prepare(rootDir, null);
    }

    /** 幂等准备：重复调用不会重复迁移或重复创建工作区。 */
    public static Result prepare(Path rootDir, String defaultWorkspaceName) {
        if (rootDir == null) {
            throw new IllegalArgumentException("数据根目录不能为 null");
        }
        Path root = rootDir.toAbsolutePath().normalize();
        try {
            Files.createDirectories(WorkspacePaths.workspacesRoot(root));
        } catch (IOException e) {
            throw new IllegalStateException("无法创建数据根目录：" + root, e);
        }
        IdentityDatabase identity = new IdentityDatabase(root.resolve("identity.db"));
        identity.initialize();
        WorkspaceRegistry registry = new WorkspaceRegistry(identity, root);

        // 先恢复上次进程中断留下的状态：RUNNING 迁移 → FAILED；MIGRATING/PROVISIONING 未验证 → FAILED。
        reconcile(registry, root);
        adoptOrphanWorkspaces(registry, root);

        String warning = null;
        List<LocalWorkspace> verified = new ArrayList<>();
        for (LocalWorkspace workspace : registry.listVerifiedWorkspaces()) {
            try {
                WorkspacePaths.requireExistingWorkspaceDirectory(root, workspace.directory());
                verified.add(workspace);
            } catch (RuntimeException missing) {
                warning = "工作区目录不可用：" + workspace.displayName();
            }
        }

        LocalWorkspace chosen = null;
        Optional<LocalWorkspace> active = registry.activeWorkspace();
        if (active.isPresent()) {
            LocalWorkspace activeWorkspace = active.get();
            boolean listed = verified.stream()
                    .anyMatch(workspace -> workspace.id().equals(activeWorkspace.id()));
            if (listed) {
                WorkspaceVerification.Result verification = WorkspaceVerification.verifyForActivation(
                        root, activeWorkspace.directory());
                if (verification.ok()) {
                    chosen = activeWorkspace;
                } else {
                    registry.markWorkspaceFailed(activeWorkspace.id(), verification.reason());
                    registry.clearActiveWorkspace();
                    verified.removeIf(workspace -> workspace.id().equals(activeWorkspace.id()));
                    warning = "上次当前工作区校验失败，已标记 FAILED：" + verification.reason();
                }
            } else {
                registry.clearActiveWorkspace();
                if (warning == null) {
                    warning = "上次当前工作区未通过校验或目录缺失，已改用其他已验证工作区";
                }
            }
        }
        if (chosen == null && !verified.isEmpty()) {
            chosen = mostRecent(verified);
        }
        if (chosen != null) {
            String message = warning == null ? "已选择工作区：" + chosen.displayName() : warning;
            return new Result(root, registry, chosen, false, false, false, message, null);
        }

        if (WorkspaceMigrationService.legacyDataPresent(root)) {
            if (WorkspaceMigrationService.hasVerifiedMigration(registry, root)) {
                return new Result(root, registry, null, true, false, false,
                        "已有成功迁移记录但当前没有可用工作区；保留的旧库不会重复迁移，请选择或新建工作区",
                        registry.findLatestMigration(root.toString()).orElse(null));
            }
            WorkspaceMigrationService.Outcome outcome = new WorkspaceMigrationService()
                    .migrateLegacy(registry, root, defaultWorkspaceName);
            if (outcome.success() && outcome.workspace() != null) {
                return new Result(root, registry, outcome.workspace(), false, true, false,
                        outcome.message(), outcome.record());
            }
            return new Result(root, registry, null, false, false, true,
                    outcome.message(), outcome.record());
        }
        return new Result(root, registry, null, true, false, false,
                warning == null ? "首次启动：请选择本地模式或本地账号" : warning, null);
    }

    /**
     * 启动恢复：把上次进程中断留下的迁移状态收敛到安全状态，返回修复条数。
     *
     * <p>RUNNING 迁移记录一律 FAILED（其目标工作区同步 FAILED/不激活）；MIGRATING 工作区只有在
     * 同一目标已有 VERIFIED 迁移记录且目标库完整性复核通过时才修复为 VERIFIED，否则 FAILED；
     * PROVISIONING（创建后未完成首次初始化）一律 FAILED，避免把半成品目录当成可用工作区。</p>
     */
    public static int reconcile(WorkspaceRegistry registry, Path rootDir) {
        if (registry == null || rootDir == null) {
            throw new IllegalArgumentException("registry/rootDir 不能为 null");
        }
        Path root = rootDir.toAbsolutePath().normalize();
        int repaired = 0;
        for (WorkspaceRegistry.MigrationRecord record : registry.listMigrations()) {
            if (!WorkspaceRegistry.MigrationRecord.STATUS_RUNNING.equalsIgnoreCase(record.status())) {
                continue;
            }
            String error = "启动恢复：上次迁移未完成（进程中断），已标记失败";
            LocalWorkspace target = record.targetWorkspaceId() == null ? null
                    : registry.findWorkspace(record.targetWorkspaceId()).orElse(null);
            if (target != null && target.verified()) {
                WorkspaceVerification.Result verification = WorkspaceVerification
                        .verifyAfterInitialization(root, target.directory());
                if (verification.ok()) {
                    registry.updateMigration(record.id(),
                            WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED,
                            record.sourceSchema(), verification.schemaVersion(),
                            record.sourceDbSha256(), record.targetDbSha256(), null,
                            "{\"reconciled\":\"startup\"}");
                    registry.logEvent("WORKSPACE_MIGRATION_RECONCILED", null, target.id(),
                            "RUNNING 记录修复为 VERIFIED（目标库完整性复核通过）");
                    repaired++;
                    continue;
                }
            }
            registry.updateMigration(record.id(), WorkspaceRegistry.MigrationRecord.STATUS_FAILED,
                    record.sourceSchema(), record.targetSchema(), null, null, error,
                    "{\"reconciled\":\"startup\"}");
            if (target != null && !target.verified()) {
                registry.markWorkspaceFailed(target.id(), error);
            }
            registry.logEvent("WORKSPACE_MIGRATION_RECONCILED", null,
                    target == null ? null : target.id(), error);
            repaired++;
        }
        for (LocalWorkspace workspace : registry.listWorkspaces()) {
            if (workspace.migrating()) {
                WorkspaceRegistry.MigrationRecord verified = latestVerifiedMigration(registry, workspace.id());
                if (verified != null) {
                    WorkspaceVerification.Result verification = WorkspaceVerification
                            .verifyAfterInitialization(root, workspace.directory());
                    if (verification.ok()) {
                        registry.markWorkspaceVerified(workspace.id(), verification.schemaVersion());
                        registry.logEvent("WORKSPACE_MIGRATION_RECOVERED", null, workspace.id(),
                                "MIGRATING 记录修复为 VERIFIED（VERIFIED 迁移记录且目标库完整）");
                        repaired++;
                        continue;
                    }
                }
                registry.markWorkspaceFailed(workspace.id(), "启动恢复：迁移未完成，工作区不得激活");
                repaired++;
            } else if (workspace.provisioning()) {
                registry.markWorkspaceFailed(workspace.id(), "启动恢复：工作区未完成首次初始化（PROVISIONING）");
                repaired++;
            } else if (workspace.legacyActiveState()) {
                // 3.4-A 旧库的工作区状态是 ACTIVE；升级时重新校验业务库后迁移为 VERIFIED/FAILED。
                // 目录暂时不可用（如外置盘未挂载）时保留旧状态等下次重试，不把它永久标 FAILED。
                if (!Files.isDirectory(workspace.directory())) {
                    registry.logEvent("WORKSPACE_LEGACY_STATE_PENDING", null, workspace.id(),
                            "旧 ACTIVE 工作区目录暂不可用，保留状态等待下次启动重试");
                    repaired++;
                    continue;
                }
                WorkspaceVerification.Result verification = WorkspaceVerification
                        .verifyForActivation(root, workspace.directory());
                if (verification.ok()) {
                    registry.markWorkspaceVerified(workspace.id(), verification.schemaVersion());
                    registry.logEvent("WORKSPACE_LEGACY_STATE_UPGRADED", null, workspace.id(),
                            "ACTIVE -> VERIFIED（业务库完整性复核通过）");
                } else {
                    registry.markWorkspaceFailed(workspace.id(),
                            "启动升级：旧 ACTIVE 工作区校验失败：" + verification.reason());
                }
                repaired++;
            }
        }
        return repaired;
    }

    /** 新建一个空本地工作区（可选绑定本地账号），并完成“空业务库 + integrity_check”首次初始化。 */
    public static LocalWorkspace createDefaultWorkspace(WorkspaceRegistry registry,
                                                        AccountIdentity account,
                                                        String displayName) {
        if (registry == null) {
            throw new IllegalArgumentException("WorkspaceRegistry 不能为 null");
        }
        LocalWorkspace workspace = registry.createWorkspace(displayName,
                account == null ? null : account.id());
        try {
            WorkspacePaths.requireExistingWorkspaceDirectory(registry.rootDir(), workspace.directory());
            int emptySchema = WorkspaceVerification.initializeEmptyWorkspace(workspace.directory());
            if (!"ok".equalsIgnoreCase(WorkspaceVerification.integrityCheck(workspace.databaseFile()))) {
                throw new IllegalStateException("新建工作区业务库完整性检查失败");
            }
            registry.markWorkspaceVerified(workspace.id(), emptySchema);
            LocalWorkspace verified = registry.findWorkspace(workspace.id()).orElse(workspace);
            if (account != null) {
                registry.bind(account.id(), verified.id(), "OWNER");
                if (account.local()) {
                    registry.setActiveAccount(account.id());
                }
            }
            new EntitlementService(registry).ensureLocalDefaults(verified, account);
            registry.registerDevice(account == null ? null : account.id(), verified.id(),
                    "本机设备", System.getProperty("os.name", "unknown"));
            registry.logEvent("WORKSPACE_CREATED", account == null ? null : account.id(),
                    verified.id(), verified.directory().toString());
            return verified;
        } catch (RuntimeException | IOException | java.sql.SQLException failure) {
            String message = failure.getMessage() == null
                    ? failure.getClass().getSimpleName() : failure.getMessage();
            registry.markWorkspaceFailed(workspace.id(), message);
            registry.logEvent("WORKSPACE_CREATE_FAILED", account == null ? null : account.id(),
                    workspace.id(), message);
            throw new WorkspaceRegistry.IdentityRuntimeException("创建本地工作区失败：" + message, failure);
        }
    }

    /**
     * 激活工作区：复核 VERIFIED/目录边界/业务库完整性 → 切换 StoragePaths 业务目录
     * → 持久化当前选择 → 恢复本地账号上下文。
     *
     * <p>校验失败会把工作区标 FAILED 并抛出异常，绝不把未验证目录用于业务读写。</p>
     */
    public static WorkspaceContext activate(WorkspaceRegistry registry, LocalWorkspace workspace,
                                            AccountIdentity account, String mode) {
        if (registry == null || workspace == null) {
            throw new IllegalArgumentException("registry/workspace 不能为空");
        }
        LocalWorkspace stored = registry.findWorkspace(workspace.id())
                .orElseThrow(() -> new IllegalArgumentException("工作区未登记：" + workspace.id()));
        if (!stored.verified()) {
            throw new IllegalArgumentException("工作区尚未通过校验（state=" + stored.state()
                    + "），不能激活：" + stored.displayName());
        }
        WorkspaceVerification.Result verification = WorkspaceVerification
                .verifyForActivation(registry.rootDir(), stored.directory());
        if (!verification.ok()) {
            registry.markWorkspaceFailed(stored.id(), verification.reason());
            throw new IllegalStateException("工作区校验失败，已标记 FAILED：" + verification.reason());
        }
        StoragePaths.activateWorkspace(stored.directory());
        registry.setActiveWorkspace(stored.id());
        AccountIdentity resolved = account;
        if (resolved == null) {
            resolved = registry.localAccountForWorkspace(stored.id()).orElse(null);
        } else if (resolved.local()) {
            registry.setActiveAccount(resolved.id());
        }
        String actualMode = mode == null || WorkspaceContext.MODE_LOCAL.equals(mode)
                ? (resolved == null ? WorkspaceContext.MODE_LOCAL : WorkspaceContext.MODE_LOCAL_ACCOUNT)
                : mode;
        WorkspaceContext context = new WorkspaceContext(stored, resolved, registry.rootDir(), actualMode);
        WorkspaceContext.setCurrent(context);
        registry.logEvent("WORKSPACE_ACTIVATED", resolved == null ? null : resolved.id(),
                stored.id(), actualMode);
        return context;
    }

    /** 业务库初始化完成后回写实际 schema 版本，便于身份库审计/未来升级判断。 */
    public static void recordBusinessSchema(WorkspaceRegistry registry, LocalWorkspace workspace,
                                            int schemaVersion) {
        if (registry == null || workspace == null) {
            return;
        }
        registry.updateBusinessSchemaVersion(workspace.id(), schemaVersion);
    }

    /** 列出根目录下已通过校验的工作区（供账号中心/选择器使用）；只认 VERIFIED。 */
    public static List<LocalWorkspace> listWorkspaces(Path rootDir) {
        if (rootDir == null) {
            return List.of();
        }
        Path root = rootDir.toAbsolutePath().normalize();
        IdentityDatabase identity = new IdentityDatabase(root.resolve("identity.db"));
        WorkspaceRegistry registry = new WorkspaceRegistry(identity, root);
        return registry.listVerifiedWorkspaces();
    }

    private static WorkspaceRegistry.MigrationRecord latestVerifiedMigration(WorkspaceRegistry registry,
                                                                              String workspaceId) {
        for (WorkspaceRegistry.MigrationRecord record : registry.listMigrations()) {
            if (workspaceId.equals(record.targetWorkspaceId())
                    && WorkspaceRegistry.MigrationRecord.STATUS_VERIFIED.equalsIgnoreCase(record.status())) {
                return record;
            }
        }
        return null;
    }

    private static void adoptOrphanWorkspaces(WorkspaceRegistry registry, Path rootDir) {
        Path workspacesRoot = WorkspacePaths.workspacesRoot(rootDir);
        if (!Files.isDirectory(workspacesRoot)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(workspacesRoot)) {
            for (Path candidate : stream) {
                String name = candidate.getFileName().toString();
                if (name.startsWith(".")) {
                    continue;
                }
                if (Files.isSymbolicLink(candidate)
                        || !Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                try {
                    WorkspacePaths.requireExistingWorkspaceDirectory(rootDir, candidate);
                } catch (RuntimeException invalid) {
                    continue;
                }
                if (registry.findByDirectory(candidate).isPresent()) {
                    continue;
                }
                Path databaseFile = candidate.resolve(WorkspaceVerification.DB_FILE_NAME);
                if (!Files.isRegularFile(databaseFile)) {
                    continue;
                }
                LocalWorkspace adopted;
                try {
                    adopted = registry.adoptWorkspace(candidate, name);
                } catch (RuntimeException invalid) {
                    continue;
                }
                WorkspaceVerification.Result verification = WorkspaceVerification
                        .verifyAdoptable(rootDir, candidate);
                if (verification.ok()) {
                    registry.markWorkspaceVerified(adopted.id(), verification.schemaVersion());
                    registry.logEvent("WORKSPACE_ORPHAN_ADOPTED", null, adopted.id(), candidate.toString());
                } else {
                    registry.markWorkspaceFailed(adopted.id(),
                            "孤儿工作区校验失败：" + verification.reason());
                    registry.logEvent("WORKSPACE_ORPHAN_REJECTED", null, adopted.id(),
                            verification.reason());
                }
            }
        } catch (IOException ignored) {
            // 收养失败不阻塞启动；已登记工作区仍可正常使用
        }
    }

    private static LocalWorkspace mostRecent(List<LocalWorkspace> workspaces) {
        return workspaces.stream()
                .max(Comparator.comparing((LocalWorkspace workspace) ->
                        workspace.lastOpenedAt() == null ? "" : workspace.lastOpenedAt())
                        .thenComparing(LocalWorkspace::createdAt))
                .orElse(null);
    }
}
