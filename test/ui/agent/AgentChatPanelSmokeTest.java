package ui.agent;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javafx.application.Platform;
import javafx.scene.Scene;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import util.StoragePaths;

/** M4 Agent 对话面板冒烟：真实工具包构造、工具栏/输入区存在、离线运行时可用。 */
class AgentChatPanelSmokeTest {

    private static boolean fxReady;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File("target/m4-agent-ui-data").getAbsolutePath());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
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
        try {
            fxReady = latch.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fxReady = false;
        }
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("构造面板并展示工具栏/输入区，不崩溃")
    void buildsPanelAndShowsControls() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 Agent 面板冒烟");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                Scene[] holder = new Scene[1];
                AgentChatPanel panel = new AgentChatPanel(plan, () -> holder[0], () -> { });
                Scene scene = new Scene((javafx.scene.Parent) panel.createView(), 1000, 760);
                holder[0] = scene;
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                panel.updateTexts();
                assertNotNull(panel.createView());
                assertTrue(scene.getRoot().lookupAll(".modern-button").size() >= 4);
                assertTrue(scene.getRoot().lookupAll(".text-area").size() >= 1);
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "Agent 面板构造超时");
        if (error.get() != null) {
            throw new AssertionError("Agent 面板构造失败", error.get());
        }
    }
}