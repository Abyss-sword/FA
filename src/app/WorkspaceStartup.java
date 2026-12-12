package app;

import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceRegistry;
import application.identity.WorkspaceSwitchService;
import application.identity.WorkspaceVerification;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.stage.Stage;
import storage.Database;
import ui.MainView;
import ui.identity.AccountCenterDialog;
import ui.identity.WorkspaceLaunchDialog;
import util.AppLog;
import util.LanguageManager;
import util.StoragePaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;

/**
 * 3.4-B A 启动/切换工作区的应用级编排（MainApp 保持薄层）。
 *
 * <p>启动顺序（MainApp 保证）：解析数据根目录 → 获取根级 {@link SingleInstanceGuard} →
 * {@code WorkspaceStartup.prepare}（身份库、启动恢复、选 VERIFIED 目标并校验）→
 * {@code StoragePaths.activateWorkspace} → {@code Database.initialize()} → {@code recordSchema} 复核。</p>
 *
 * <p>切换采用真进程边界：旧进程只持久化“下次启动工作区”并停止运行时资源后退出；
 * 新进程重新获取根级单实例锁、重新校验 VERIFIED 后才激活目标目录。</p>
 */
public final class WorkspaceStartup {

    /** 启动准备结果；exitRequested=true 表示用户退出/无法继续。 */
    public record Prepared(WorkspaceRegistry registry, LocalWorkspace workspace,
                           AccountIdentity account, boolean migrated, boolean legacyFallback,
                           String message, boolean exitRequested) {
    }

    private WorkspaceStartup() {
    }

    /** 在业务 Database.initialize() 之前调用；内部完成 VERIFIED 校验与 StoragePaths 激活。 */
    public static Prepared prepare(Stage owner) {
        Path root = StoragePaths.dataDir();
        WorkspaceBootstrap.Result bootstrap = WorkspaceBootstrap.prepare(root);
        if (bootstrap.legacyFallback()) {
            AppLog.warn("工作区准备失败，使用旧数据目录兼容模式：" + bootstrap.message());
            WorkspaceContext.setCurrent(new WorkspaceContext(null, null, bootstrap.rootDir(),
                    WorkspaceContext.MODE_LEGACY));
            return new Prepared(bootstrap.registry(), null, null, false, true,
                    bootstrap.message(), false);
        }
        if (bootstrap.firstRun()) {
            WorkspaceLaunchDialog.Choice choice = WorkspaceLaunchDialog.show(owner, bootstrap.registry());
            if (choice == null || choice.exit()) {
                return new Prepared(bootstrap.registry(), null, null, false, false,
                        "用户退出首次工作区选择", true);
            }
            LocalWorkspace workspace = choice.workspace();
            if (workspace == null) {
                workspace = WorkspaceBootstrap.createDefaultWorkspace(bootstrap.registry(),
                        choice.account(), "本地工作区");
            }
            // 只有 VERIFIED 工作区能走到 activate；新工作区已在创建时完成空库 integrity_check。
            WorkspaceContext context = WorkspaceBootstrap.activate(bootstrap.registry(), workspace,
                    choice.account(), choice.account() == null ? WorkspaceContext.MODE_LOCAL
                            : WorkspaceContext.MODE_LOCAL_ACCOUNT);
            return new Prepared(bootstrap.registry(), context.workspace(), context.account(),
                    bootstrap.migrated(), false, "已创建/选择本地工作区", false);
        }
        LocalWorkspace active = bootstrap.activeWorkspace();
        if (active == null) {
            return new Prepared(bootstrap.registry(), null, null, false, false,
                    bootstrap.message() == null ? "没有可用的已验证工作区" : bootstrap.message(), true);
        }
        // 激活时重新校验 VERIFIED + 目录边界 + 业务库 integrity/user_version，并恢复本地账号。
        WorkspaceContext context = WorkspaceBootstrap.activate(bootstrap.registry(), active, null,
                WorkspaceContext.MODE_LOCAL);
        return new Prepared(bootstrap.registry(), context.workspace(), context.account(),
                bootstrap.migrated(), false, bootstrap.message(), false);
    }

    /**
     * 业务库初始化完成后复核：integrity_check=ok 且 user_version=当前 schema，然后回写版本并标 VERIFIED。
     *
     * <p>复核失败会把工作区标 FAILED 并抛出异常，阻止应用在半成品/损坏库上继续运行。</p>
     */
    public static void recordSchema(Prepared prepared) {
        if (prepared == null || prepared.registry() == null || prepared.workspace() == null) {
            return;
        }
        WorkspaceRegistry registry = prepared.registry();
        LocalWorkspace workspace = prepared.workspace();
        WorkspaceVerification.Result verification = WorkspaceVerification
                .verifyAfterInitialization(registry.rootDir(), workspace.directory());
        if (!verification.ok()) {
            registry.markWorkspaceFailed(workspace.id(), "启动后业务库校验失败：" + verification.reason());
            throw new IllegalStateException("工作区业务库校验失败：" + verification.reason());
        }
        int schemaVersion = Database.getSchemaVersion();
        registry.updateBusinessSchemaVersion(workspace.id(), schemaVersion);
        registry.markWorkspaceVerified(workspace.id(), schemaVersion);
        registry.logEvent("WORKSPACE_VERIFIED",
                prepared.account() == null ? null : prepared.account().id(),
                workspace.id(), "schema=v" + schemaVersion);
    }

    /** 迁移成功/兼容模式启动后的非阻塞提示（主窗口已显示后调用）。 */
    public static void showBootstrapNotices(Stage owner, Prepared prepared) {
        if (prepared == null) {
            return;
        }
        if (prepared.legacyFallback()) {
            Alert alert = new Alert(Alert.AlertType.WARNING);
            alert.setTitle(message("workspace.legacy.fallback.title", "工作区准备失败"));
            alert.setHeaderText(null);
            alert.setContentText(MessageFormat.format(
                    message("workspace.legacy.fallback.message",
                            "旧数据未被修改，应用暂时使用原数据目录。原因：{0}；下次启动会重试迁移。"),
                    prepared.message() == null ? "" : prepared.message()));
            alert.showAndWait();
        } else if (prepared.migrated() && prepared.workspace() != null) {
            ui.Toast.show(owner.getScene(), MessageFormat.format(
                    message("workspace.migration.notice", "旧数据已安全迁移到工作区：{0}"),
                    prepared.workspace().displayName()));
        }
    }

    /** MainView/菜单入口：账号中心或工作区选择（本地模式，无云协调器）。 */
    public static void openAccountCenter(Stage owner, Prepared prepared, MainView mainView) {
        openAccountCenter(owner, prepared, mainView, null);
    }

    /** MainView/菜单入口：账号中心或工作区选择（可注入云账号协调器）。 */
    public static void openAccountCenter(Stage owner, Prepared prepared, MainView mainView,
                                         application.cloud.session.CloudAccountCoordinator cloudCoordinator) {
        if (prepared == null || prepared.registry() == null || owner == null) {
            return;
        }
        WorkspaceRegistry registry = prepared.registry();
        WorkspaceContext context = WorkspaceContext.current();
        if (context == null || context.workspace() == null) {
            WorkspaceLaunchDialog.Choice choice = WorkspaceLaunchDialog.show(owner, registry);
            if (choice != null && !choice.exit() && choice.workspace() != null) {
                requestSwitch(owner, prepared, mainView, choice.workspace());
            }
            return;
        }
        AccountCenterDialog.Request request = AccountCenterDialog.show(owner, registry,
                context.account(), context.workspace(), cloudCoordinator);
        if (request == null) {
            return;
        }
        if (request.account() != null) {
            if (request.account().local()) {
                registry.setActiveAccount(request.account().id());
            }
            WorkspaceContext.setCurrent(new WorkspaceContext(context.workspace(),
                    request.account(), context.rootDir(), WorkspaceContext.MODE_LOCAL_ACCOUNT));
        }
        if (request.switchTo() != null
                && !request.switchTo().id().equals(context.workspace().id())) {
            requestSwitch(owner, prepared, mainView, request.switchTo());
        }
    }

    private static void requestSwitch(Stage owner, Prepared prepared, MainView mainView,
                                      LocalWorkspace target) {
        String invalid = WorkspaceSwitchService.validate(prepared.registry(), target);
        if (invalid != null) {
            showError(owner, invalid);
            return;
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.setTitle(message("workspace.switch.confirm.title", "切换工作区"));
        confirm.setHeaderText(null);
        confirm.setContentText(MessageFormat.format(
                message("workspace.switch.confirm.message",
                        "切换到工作区「{0}」需要安全重启应用：会保存当前草稿、停止后台任务与局域网 API、关闭数据库。"
                                + "切换后所有业务访问只指向新工作区。是否继续？"),
                target.displayName()));
        if (confirm.showAndWait().orElse(javafx.scene.control.ButtonType.CANCEL)
                != javafx.scene.control.ButtonType.OK) {
            return;
        }
        WorkspaceSwitchService.Ports ports = new WorkspaceSwitchService.Ports() {
            @Override
            public void persistDraftsAndStopBackgroundTasks() {
                if (mainView != null) {
                    mainView.shutdown();
                }
            }

            @Override
            public void closeLanApi() {
                api.ApiServerManager.stop();
            }

            @Override
            public void clearCaches() {
                util.AppLog.info("工作区切换：已清理旧上下文并进入安全重启流程");
            }

            @Override
            public void requestProcessRestart(LocalWorkspace restartTarget) {
                // 退出/重启由本方法返回后统一处理，避免在事务中途 Platform.exit
            }
        };
        WorkspaceSwitchService.Outcome outcome = WorkspaceSwitchService.switchTo(
                prepared.registry(), target, ports);
        if (!outcome.accepted()) {
            showError(owner, outcome.message());
            return;
        }
        Alert done = new Alert(Alert.AlertType.INFORMATION);
        done.setTitle(message("workspace.switch.done.title", "工作区已切换"));
        done.setHeaderText(null);
        done.setContentText(MessageFormat.format(
                message("workspace.switch.done.message",
                        "已选择工作区「{0}」。应用将退出；重新打开后会加载新工作区（未安装的便携版请手动重新启动）。"),
                target.displayName()));
        done.showAndWait();
        relaunchIfPackaged();
        Platform.exit();
    }

    /**
     * 已安装/app-image 启动时自动重启；开发环境由用户手动重新启动。
     *
     * <p>自动重启线程先等待 {@link SingleInstanceGuard} 释放根级锁且锁文件可被重新锁定，
     * 再启动新进程，避免旧进程未退出时新进程被单实例锁挡住。</p>
     */
    private static void relaunchIfPackaged() {
        String appPath = System.getProperty("jpackage.app-path");
        if (appPath == null || appPath.isBlank() || !Files.isRegularFile(Path.of(appPath))) {
            return;
        }
        Thread relaunch = new Thread(() -> {
            try {
                boolean released = SingleInstanceGuard.awaitReleased(20000L);
                boolean lockFree = SingleInstanceGuard.awaitLockFileReleasable(20000L);
                if (!released || !lockFree) {
                    AppLog.warn("等待旧进程释放单实例锁超时，尝试重启：released=" + released
                            + " lockFree=" + lockFree);
                }
                Thread.sleep(300L);
                for (int attempt = 1; attempt <= 3; attempt++) {
                    try {
                        new ProcessBuilder(appPath).start();
                        return;
                    } catch (IOException startFailure) {
                        AppLog.warn("第 " + attempt + " 次自动重启失败：" + startFailure.getMessage());
                        Thread.sleep(700L);
                    }
                }
                AppLog.warn("自动重启失败，用户仍可手动打开；工作区选择已持久化");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Exception failure) {
                // 自动重启失败时用户仍可手动打开；旧数据与选择已经持久化
                AppLog.warn("自动重启异常：" + failure.getMessage());
            }
        }, "fitness-workspace-relaunch");
        relaunch.setDaemon(false);
        relaunch.start();
    }

    private static void showError(Stage owner, String text) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(message("workspace.switch.failed.title", "切换工作区失败"));
        alert.setHeaderText(null);
        alert.setContentText(text == null ? "" : text);
        alert.showAndWait();
    }

    private static String message(String key, String fallback) {
        try {
            String text = LanguageManager.getInstance().getString(key);
            return text == null || text.isBlank() || text.equals(key) ? fallback : text;
        } catch (RuntimeException ex) {
            return fallback;
        }
    }
}
