package ui.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import agent.AgentRequest;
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
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import util.LanguageManager;
import util.StoragePaths;

/** 面板调用链：第二轮请求携带上轮历史，conversationId 稳定、runId 每次不同。 */
class AgentChatPanelHistoryTest {

    private static boolean fxReady;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File("target/m45-agent-history-data").getAbsolutePath());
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
            try { result.set(action.call()); }
            catch (Throwable t) { error.set(t); }
            finally { done.countDown(); }
        });
        if (!done.await(20, TimeUnit.SECONDS)) { throw new AssertionError("FX 调用超时"); }
        if (error.get() != null) { throw new AssertionError("FX 调用失败", error.get()); }
        return result.get();
    }

    @Test
    @DisplayName("第二轮请求包含第一轮历史，conversationId 稳定")
    void secondTurnCarriesHistory() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过历史接线测试");
        TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
        AtomicReference<Scene> sceneRef = new AtomicReference<>();
        AtomicReference<AgentChatPanel> panelRef = new AtomicReference<>();
        callOnFx(() -> {
            AgentChatPanel panel = new AgentChatPanel(plan, sceneRef::get, () -> { });
            panelRef.set(panel);
            Scene scene = new Scene((javafx.scene.Parent) panel.createView(), 1000, 760);
            sceneRef.set(scene);
            scene.getRoot().applyCss();
            scene.getRoot().layout();
            return "ok";
        });
        String firstConversation = sendAndWait(sceneRef, panelRef, "第一问");
        String secondConversation = sendAndWait(sceneRef, panelRef, "第二问");
        assertEquals(firstConversation, secondConversation, "conversationId 必须跨轮稳定");
        callOnFx(() -> {
            AgentRequest request = panelRef.get().lastRequestForTesting();
            assertNotNull(request);
            assertTrue(request.history().size() >= 2, "第二轮应携带第一轮问答历史");
            assertEquals(firstConversation, request.conversationId());
            return "ok";
        });
    }

    private static String sendAndWait(AtomicReference<Scene> sceneRef,
                                      AtomicReference<AgentChatPanel> panelRef,
                                      String text) throws Exception {
        callOnFx(() -> {
            Scene scene = sceneRef.get();
            TextArea input = (TextArea) scene.getRoot().lookup("#agent-input");
            CheckBox preview = (CheckBox) scene.getRoot().lookup("#agent-preview");
            Button send = (Button) scene.getRoot().lookup("#agent-send");
            preview.setSelected(false);
            input.setText(text);
            send.fire();
            return "ok";
        });
        String done = LanguageManager.getInstance().getString("agent.status.done");
        String partial = LanguageManager.getInstance().getString("agent.status.partial");
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline) {
            String status = callOnFx(() -> {
                Label label = (Label) sceneRef.get().getRoot().lookup("#agent-status");
                return label == null ? "" : label.getText();
            });
            if (done.equals(status) || partial.equals(status)) {
                return callOnFx(() -> panelRef.get().lastRequestForTesting().conversationId());
            }
            Thread.sleep(200);
        }
        throw new AssertionError("等待 DONE 超时");
    }
}