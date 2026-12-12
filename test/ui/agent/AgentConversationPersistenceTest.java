package ui.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import service.AgentConversationStore;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import util.LanguageManager;
import util.StoragePaths;

/** 新对话持久化：发送后落盘，重启/新面板可加载；删除只能显式调用（无自动清理）。 */
class AgentConversationPersistenceTest {

    private static boolean fxReady;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File("target/m4-agent-persist-data").getAbsolutePath());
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
    @DisplayName("新对话发送后落盘，新面板可加载；显式删除才移除")
    void persistedConversationSurvivesPanelRecreation() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过持久化测试");
        TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
        for (AgentConversationStore.Conversation old : AgentConversationStore.list(plan.getName())) {
            AgentConversationStore.delete(plan.getName(), old.id());
        }
        AtomicReference<Scene> sceneRef = new AtomicReference<>();
        callOnFx(() -> {
            AgentChatPanel panel = new AgentChatPanel(plan, sceneRef::get, () -> { });
            Scene scene = new Scene((javafx.scene.Parent) panel.createView(), 1000, 760);
            sceneRef.set(scene);
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            TextArea input = (TextArea) scene.getRoot().lookup("#agent-input");
            CheckBox preview = (CheckBox) scene.getRoot().lookup("#agent-preview");
            Button send = (Button) scene.getRoot().lookup("#agent-send");
            preview.setSelected(false);
            input.setText("请给我本周训练建议");
            send.fire();
            return "ok";
        });
        String doneText = LanguageManager.getInstance().getString("agent.status.done");
        String partialText = LanguageManager.getInstance().getString("agent.status.partial");
        String status = "";
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            Label label = (Label) sceneRef.get().getRoot().lookup("#agent-status");
            status = callOnFx(() -> label == null ? "" : label.getText());
            if (doneText.equals(status) || partialText.equals(status)) {
                break;
            }
            Thread.sleep(200);
        }
        assertTrue(doneText.equals(status) || partialText.equals(status),
                "状态应落在完成/部分完成，实际：" + status);
        List<AgentConversationStore.Conversation> saved = AgentConversationStore.list(plan.getName());
        assertEquals(1, saved.size(), "新对话应自动落盘");
        assertFalse(saved.get(0).messages().isEmpty());
        assertTrue(saved.get(0).messages().size() >= 2, "应包含用户与助手消息");

        AtomicReference<String> historyText = new AtomicReference<>("");
        callOnFx(() -> {
            AgentChatPanel second = new AgentChatPanel(plan, () -> sceneRef.get(), () -> { });
            Scene scene = new Scene((javafx.scene.Parent) second.createView(), 1000, 760);
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            VBox history = (VBox) scene.getRoot().lookup("#agent-history");
            assertNotNull(history);
            StringBuilder text = new StringBuilder();
            for (javafx.scene.Node node : history.getChildren()) {
                if (node instanceof Button button) {
                    text.append(button.getText()).append('\n');
                } else if (node instanceof javafx.scene.layout.HBox row) {
                    for (javafx.scene.Node child : row.getChildren()) {
                        if (child instanceof Button button) {
                            text.append(button.getText()).append('\n');
                        }
                    }
                }
            }
            historyText.set(text.toString());
            return "ok";
        });
        assertTrue(historyText.get().contains("请给我本周训练建议"),
                "新面板历史应包含已保存对话：" + historyText.get());
        assertTrue(AgentConversationStore.list(plan.getName()).size() == 1,
                "加载历史不得自动删除/复制对话");

        assertTrue(AgentConversationStore.delete(plan.getName(), saved.get(0).id()));
        assertTrue(AgentConversationStore.list(plan.getName()).isEmpty());
    }
}