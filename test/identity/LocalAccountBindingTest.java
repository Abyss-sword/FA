package identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import application.identity.AccountBindingService;
import application.identity.AuthenticationService;
import application.identity.AccountIdentity;
import application.identity.LocalAuthenticationService;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceRegistry;
import storage.Database;
import storage.identity.IdentityDatabase;
import util.StoragePaths;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 本地身份绑定 / 重启恢复 / 解绑 / 密码不支持测试（3.4-B A）。
 *
 * <p>本地空间没有真实云端认证：{@code passwordAuthenticationSupported()=false}，不接受也不保存密码；
 * 激活工作区时只按 active_account_id / 唯一 LOCAL 绑定恢复上下文账号。</p>
 */
class LocalAccountBindingTest {

    @TempDir
    Path tempDir;

    private Path root;
    private WorkspaceRegistry registry;

    @BeforeEach
    void setUp() {
        root = tempDir.resolve("root");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        resetRuntimeState();
        IdentityDatabase identityDatabase = new IdentityDatabase(root.resolve("identity.db"));
        identityDatabase.initialize();
        registry = new WorkspaceRegistry(identityDatabase, root);
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        resetRuntimeState();
    }

    private static void resetRuntimeState() {
        WorkspaceContext.clearForTesting();
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("激活工作区恢复唯一 LOCAL 绑定账号；重启（新 registry）后仍恢复")
    void activationRestoresBoundLocalAccountAcrossRestart() {
        AccountIdentity account = registry.createLocalAccount("本机用户");
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, account,
                "账号工作区");

        WorkspaceContext first = WorkspaceBootstrap.activate(registry, workspace, null,
                WorkspaceContext.MODE_LOCAL);
        assertEquals(account.id(), first.account().id(), "激活时应恢复唯一 LOCAL 绑定账号");
        assertEquals(WorkspaceContext.MODE_LOCAL_ACCOUNT, first.runtimeMode());
        assertEquals(account.id(), registry.activeAccountId().orElseThrow());

        WorkspaceRegistry reopened = new WorkspaceRegistry(
                new IdentityDatabase(root.resolve("identity.db")), root);
        WorkspaceContext restarted = WorkspaceBootstrap.activate(reopened, workspace, null,
                WorkspaceContext.MODE_LOCAL);
        assertEquals(account.id(), restarted.account().id(), "重启后必须恢复本地账号上下文");
    }

    @Test
    @DisplayName("多 LOCAL 绑定且无 active_account_id：不猜测账号，上下文 account=null")
    void multipleBindingsWithoutActiveAccountRestoresNull() {
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null,
                "多账号工作区");
        AccountIdentity first = registry.createLocalAccount("账号一");
        AccountIdentity second = registry.createLocalAccount("账号二");
        registry.bind(first.id(), workspace.id(), "OWNER");
        registry.bind(second.id(), workspace.id(), "OWNER");
        registry.clearActiveAccount();

        WorkspaceContext context = WorkspaceBootstrap.activate(registry, workspace, null,
                WorkspaceContext.MODE_LOCAL);
        assertNull(context.account(), "多个绑定且无当前账号时必须保持 null，不得随意选择");
        assertEquals(WorkspaceContext.MODE_LOCAL, context.runtimeMode());
    }

    @Test
    @DisplayName("解绑当前账号：清 active_account_id、清上下文账号，重复激活不再恢复")
    void unbindingCurrentAccountClearsActiveAccountAndContext() {
        AccountIdentity account = registry.createLocalAccount("解绑用户");
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, account,
                "解绑工作区");
        WorkspaceBootstrap.activate(registry, workspace, null, WorkspaceContext.MODE_LOCAL);
        assertEquals(account.id(), WorkspaceContext.current().account().id());

        AccountBindingService bindingService = new AccountBindingService(registry);
        bindingService.unbind(account.id(), workspace.id());

        assertTrue(registry.activeAccountId().isEmpty(), "解绑当前账号必须清理 active_account_id");
        assertNull(WorkspaceContext.current().account(), "运行上下文账号也要立即清理");
        assertTrue(bindingService.workspacesFor(account).isEmpty());

        WorkspaceContext afterUnbind = WorkspaceBootstrap.activate(registry, workspace, null,
                WorkspaceContext.MODE_LOCAL);
        assertNull(afterUnbind.account(), "解绑后重新激活不得恢复已解绑账号");
    }

    @Test
    @DisplayName("本地空间明确不支持密码认证：passwordAuthenticationSupported=false、无密码字段、登出清账号")
    void localSpaceDoesNotSupportPasswordAuthentication() {
        LocalAuthenticationService authentication = new LocalAuthenticationService(registry);
        assertFalse(authentication.passwordAuthenticationSupported(),
                "本地空间必须明确 passwordAuthenticationSupported=false");
        assertFalse(authentication.cloudBacked());
        assertEquals(LocalAuthenticationService.PROVIDER_ID, authentication.providerId());

        AccountIdentity account = authentication.signIn(
                new AuthenticationService.SignInRequest("本机用户", null, null, null));
        assertTrue(account.local());
        assertEquals(account.id(), registry.activeAccountId().orElseThrow(),
                "登录本地账号后应记录 active_account_id");
        assertTrue(authentication.currentAccount().isPresent());
        assertTrue(registry.findAccount(account.id()).orElseThrow().lastLoginAt() != null);

        authentication.signOut();
        assertTrue(authentication.currentAccount().isEmpty());
        assertTrue(registry.activeAccountId().isEmpty(), "登出必须清理 active_account_id");

        AccountIdentity resumed = authentication.resume(account);
        assertEquals(account.id(), resumed.id());
        assertEquals(account.id(), registry.activeAccountId().orElseThrow());
    }
}
