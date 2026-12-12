package ui.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import service.AiChatStore;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import util.StoragePaths;

/** 合并后的 AI 分析页默认导入旧 AI 分析历史，并保持旧数据不被修改。 */
class AgentLegacyHistoryImportTest {

    private static boolean fxReady;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File("target/m4-legacy-history-data").getAbsolutePath());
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

    private static void collectLabels(javafx.scene.Node node, StringBuilder text) {
        if (node instanceof Label label) {
            text.append(label.getText()).append('\n');
        }
        if (node instanceof javafx.scene.Parent parent) {
            for (javafx.scene.Node child : parent.getChildrenUnmodifiable()) {
                collectLabels(child, text);
            }
        }
    }

    @Test
    @DisplayName("旧 AiChatStore 对话自动导入历史，点击可查看且旧数据不被改写")
    void importsLegacyConversationsWithoutMutatingThem() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过旧历史导入测试");
        TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
        String conversationId = AiChatStore.newConversationId();
        AiChatStore.saveConversation(plan.getName(), conversationId,
                List.of(new AiChatStore.Message("user", "旧问题：这周怎么练"),
                        new AiChatStore.Message("assistant", "旧回答：保持三练") ));
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Boolean> imported = new AtomicReference<>(false);
        Platform.runLater(() -> {
            try {
                Scene[] holder = new Scene[1];
                AgentChatPanel panel = new AgentChatPanel(plan, () -> holder[0], () -> { });
                Scene scene = new Scene((javafx.scene.Parent) panel.createView(), 1000, 760);
                holder[0] = scene;
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                VBox history = (VBox) scene.getRoot().lookup("#agent-history");
                assertNotNull(history);
                Button legacy = null;
                for (javafx.scene.Node node : history.getChildren()) {
                    if (node instanceof Button button && button.getText() != null
                            && button.getText().contains("旧")) {
                        legacy = button;
                        break;
                    }
                }
                assertNotNull(legacy, "旧对话应出现在历史列表");
                legacy.fire();
                StringBuilder text = new StringBuilder();
                collectLabels(scene.getRoot().lookup("#agent-messages"), text);
                assertTrue(text.toString().contains("旧回答"),
                        "应渲染旧回答，实际：" + text);
                imported.set(true);
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "旧历史导入测试超时");
        if (error.get() != null) {
            throw new AssertionError("旧历史导入测试失败", error.get());
        }
        assertTrue(imported.get());
        List<AiChatStore.Message> still = AiChatStore.loadConversation(plan.getName(), conversationId);
        assertEquals(2, still.size(), "导入不得修改旧对话");
        assertEquals("旧回答：保持三练", still.get(1).content());
    }
}