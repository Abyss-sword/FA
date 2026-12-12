package ui.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.Button;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import util.LanguageManager;
import util.StoragePaths;

/** M4 Agent 面板交互验收：关闭外发预览后发送，离线运行时事件流渲染到消息区并收到 DONE。 */
class AgentChatPanelInteractionTest {

    private static boolean fxReady;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File("target/m4-agent-interaction-data").getAbsolutePath());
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

    private static String statusText(Scene scene) {
        Label status = (Label) scene.getRoot().lookup("#agent-status");
        return status == null ? "" : status.getText();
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

    private static String messagesText(Scene scene) {
        VBox box = (VBox) scene.getRoot().lookup("#agent-messages");
        if (box == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        collectLabels(box, text);
        return text.toString();
    }

    private static String callOnFx(java.util.concurrent.Callable<String> action) throws Exception {
        AtomicReference<String> result = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                result.set(action.call());
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        if (!done.await(20, TimeUnit.SECONDS)) {
            throw new AssertionError("FX 调用超时");
        }
        if (error.get() != null) {
            throw new AssertionError("FX 调用失败", error.get());
        }
        return result.get();
    }

    @Test
    @DisplayName("发送 → 离线运行时事件流渲染 → DONE，全程不阻塞")
    void sendMessageRendersOfflineAnswerAndDone() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 Agent 面板交互测试");
        AtomicReference<Scene> sceneRef = new AtomicReference<>();
        callOnFx(() -> {
            TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
            AgentChatPanel panel = new AgentChatPanel(plan, sceneRef::get, () -> { });
            Scene scene = new Scene((javafx.scene.Parent) panel.createView(), 1000, 760);
            sceneRef.set(scene);
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            TextArea input = (TextArea) scene.getRoot().lookup("#agent-input");
            CheckBox preview = (CheckBox) scene.getRoot().lookup("#agent-preview");
            Button send = (Button) scene.getRoot().lookup("#agent-send");
            assertNotNull(input);
            assertNotNull(preview);
            assertNotNull(send);
            preview.setSelected(false);
            input.setText("请给我本周训练建议");
            send.fire();
            return "ok";
        });
        String doneText = LanguageManager.getInstance().getString("agent.status.done");
        String partialText = LanguageManager.getInstance().getString("agent.status.partial");
        String status = "";
        String messages = "";
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            status = callOnFx(() -> statusText(sceneRef.get()));
            messages = callOnFx(() -> messagesText(sceneRef.get()));
            if (doneText.equals(status) || partialText.equals(status)) {
                break;
            }
            Thread.sleep(200);
        }
        assertTrue(doneText.equals(status) || partialText.equals(status),
                "应收到 DONE 事件并更新状态；实际消息：" + messages);
        if (partialText.equals(status)) {
            assertFalse(sceneRef.get().getRoot().lookupAll(".agent-evidence").isEmpty(),
                    "部分完成时必须渲染缺口说明卡，不能只显示一句话");
        }
        int toolCards = sceneRef.get().getRoot().lookupAll("#agent-tool-result-card").size();
        assertTrue(toolCards >= 1, "离线运行时工具结果应渲染为结构化卡片");
        assertTrue(messages.contains("建议") || messages.contains("数据")
                || messages.contains("训练"), "应渲染离线建议文本：" + messages);
    }
}