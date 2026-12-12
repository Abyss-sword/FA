package sync;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ui.identity.CloudSyncDialog;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 契约 §7 最小 UI：无运行时（未配置）时对话框仍可构建，控件齐全且启用按钮禁用。 */
class CloudSyncUiTest {

    private static boolean fxReady;

    @BeforeAll
    static void startToolkit() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException alreadyStarted) {
            latch.countDown();
        } catch (Throwable noDisplay) {
            fxReady = false;
            return;
        }
        fxReady = latch.await(15, TimeUnit.SECONDS);
    }

    @AfterAll
    static void tearDown() {
        // 同一 surefire fork 里其他 JavaFX 测试还要复用工具包，不调用 Platform.exit。
    }

    @Test
    void dialogBuildsWithAllControlsWhenRuntimeMissing() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                Node content = CloudSyncDialog.createContent(null);
                assertNotNull(content);
                Parent root = (Parent) content;
                for (String id : new String[] {CloudSyncDialog.ID_STATUS, CloudSyncDialog.ID_DETAIL,
                        CloudSyncDialog.ID_CONFLICTS, CloudSyncDialog.ID_CONFLICT_LIST,
                        CloudSyncDialog.ID_CREDENTIAL, CloudSyncDialog.ID_ENABLE,
                        CloudSyncDialog.ID_DISABLE, CloudSyncDialog.ID_SYNC_NOW,
                        CloudSyncDialog.ID_PUBLISH_NOW, CloudSyncDialog.ID_REFRESH,
                        CloudSyncDialog.ID_ERROR, CloudSyncDialog.ID_AUTO_NOTE}) {
                    assertNotNull(root.lookup("#" + id), "缺少控件：" + id);
                }
                Button enable = (Button) root.lookup("#" + CloudSyncDialog.ID_ENABLE);
                assertTrue(enable.isDisabled(), "未配置云服务时启用按钮必须禁用");
                assertTrue(!enable.getText().isBlank());
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(20, TimeUnit.SECONDS));
        assertNull(error.get(), error.get() == null ? "" : error.get().toString());
    }
}
