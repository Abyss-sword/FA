package ui;

import application.adaptive.AdaptiveDecisionService;
import application.adaptive.DecisionBasis;
import application.adaptive.DecisionEvent;
import application.adaptive.GoalState;
import application.adaptive.PersonalBaseline;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.AdaptiveDecisionStorage;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import ui.coach.AdaptivePanel;
import util.LanguageManager;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 自适应面板冒烟测试：真实 JavaFX 工具包构造面板，校验关键节点、异常与选择保持。
 *
 * <p>E 流验收点：refresh 不得清空用户已选决策（旧面板的 bug）。所有数据写入临时目录，
 * 不触碰真实用户数据；无显示环境自动跳过。</p>
 */
class AdaptivePanelSmokeTest {

    private static boolean fxReady;
    private static Path dataDir;

    @BeforeAll
    static void setUp() throws Exception {
        Path root = Path.of("target");
        Files.createDirectories(root);
        dataDir = Files.createTempDirectory(root, "adaptive-ui-smoke-");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toAbsolutePath().toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        seed();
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
        if (dataDir != null) {
            try (var paths = Files.walk(dataDir)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception ignored) {
                    }
                });
            } catch (Exception ignored) {
            }
        }
    }

    @Test
    @DisplayName("自适应面板关键节点存在，刷新后已选决策保持")
    void panelExposesKeyNodesAndKeepsSelectedDecision() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过自适应面板冒烟测试");
        AtomicReference<Throwable> error = new AtomicReference<>();
        AtomicReference<AdaptivePanel> panelRef = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                AtomicReference<Scene> sceneRef = new AtomicReference<>();
                AlertSink sink = (type, titleKey, messageKey, args) -> { };
                AdaptivePanel panel = new AdaptivePanel(sceneRef::get, plan, sink, false);
                panelRef.set(panel);
                Scene scene = new Scene((Parent) panel.getView(), 1200, 800);
                sceneRef.set(scene);
                Stage stage = new Stage();
                stage.setScene(scene);
                stage.setWidth(1200);
                stage.setHeight(800);
                stage.show();
                panel.refresh();
                scene.getRoot().applyCss();
                scene.getRoot().layout();

                String[] ids = {
                        "adaptive-root", "adaptive-goal-card", "adaptive-policy-card",
                        "adaptive-decisions", "adaptive-decision-detail",
                        "adaptive-proposal-card", "adaptive-outcome-card",
                        "adaptive-evaluate", "adaptive-refresh", "adaptive-lifecycle"
                };
                for (String id : ids) {
                    assertNotNull(scene.getRoot().lookup("#" + id), "缺少关键节点 #" + id);
                }
                assertTrue(panel.isTwoColumn(), "1200 宽面板应为双列布局");
                String first = panel.selectedDecisionId();
                assertNotNull(first, "有决策时默认应选中一条");
                assertEquals("decision:propose", first, "默认应选中最新决策");

                panel.selectDecision("decision:hold");
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                assertEquals("decision:hold", panel.selectedDecisionId(), "点击后应切换选中决策");
                assertNotNull(scene.getRoot().lookup("#adaptive-decision-detail"), "详情应存在");

                panel.refresh();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                assertEquals("decision:hold", panel.selectedDecisionId(), "refresh 不得清空已选决策");

                LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.ENGLISH);
                panel.updateTexts();
                assertEquals("decision:hold", panel.selectedDecisionId(), "语言切换不得清空已选决策");
                LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE);
                panel.updateTexts();
                assertEquals("decision:hold", panel.selectedDecisionId(), "语言切回不得清空已选决策");
                assertFalse(panel.selectedDecisionId().isBlank(), "选中 id 不应为空");
                stage.close();
            } catch (Throwable failure) {
                error.set(failure);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(40, TimeUnit.SECONDS), "自适应面板构造超时");
        assertNull(error.get(), error.get() == null ? "" : error.get().toString());
        assertNotNull(panelRef.get(), "面板应已构造");
    }

    private static void seed() {
        String profile = Database.DEFAULT_PROFILE_ID;
        AdaptiveDecisionService service = new AdaptiveDecisionService();
        AdaptiveDecisionStorage storage = new AdaptiveDecisionStorage();
        String now = Instant.now().toString();
        GoalState goal = new GoalState("goal:test", profile, "STRENGTH", "strength_e1rm_kg",
                "UP", "卧推", 110.0, 8, "{}", 1, "MODERATE", "ACTIVE", 2, now, now,
                "kg", null, null, 2.5, "IN_PROGRESS", null);
        service.saveGoal(goal);
        service.saveBaseline(new PersonalBaseline("baseline:test", profile, "卧推",
                "strength_e1rm_kg", 96.0, "kg", LocalDate.now().minusWeeks(6).toString(),
                LocalDate.now().toString(), 6, 14, "ANALYSIS_DATASET", "3.3", "PARTIAL",
                List.of("SMALL_SAMPLE"), LocalDate.now().plusDays(20).toString(),
                List.of("SET:s1", "SESSION:ss1"), now, goal.id(), 2, "dataset:test"));
        service.savePolicy(service.defaultPolicy(profile, "STRENGTH"));
        DecisionBasis basis = new DecisionBasis("strength_e1rm_kg", 100.0, "kg",
                "2026-11-01 ~ 2026-12-01", 96.0, "dataset:test", "MODERATE",
                "e1RM improved 4.2% over six weeks; compliance 2/3.",
                List.of("SET:set-1", "SESSION:session-1", "EXERCISE:ex-1"), 2,
                "{\"version\":\"3.3\",\"maxChangePerCycle\":0.05,\"minCooldownDays\":7,\"requiredConfidence\":\"MODERATE\",\"evaluationWindowDays\":28}",
                "UP");
        storage.appendDecision(new DecisionEvent("decision:propose", profile, goal.id(),
                "baseline:test", List.of(), "PROPOSE_CHANGE", "{}",
                List.of("TREND_TOWARD_GOAL"), "3.3", "3.3-HARDENING", "SYSTEM",
                null, 2, Instant.now().minusSeconds(3600).toString(), basis));
        storage.appendDecision(new DecisionEvent("decision:hold", profile, goal.id(),
                "baseline:test", List.of(), "HOLD", "{}", List.of("WITHIN_MAINTAIN_BAND"),
                "3.3", "3.3-HARDENING", "SYSTEM", null, 2,
                Instant.now().minusSeconds(7200).toString(), basis));
    }
}