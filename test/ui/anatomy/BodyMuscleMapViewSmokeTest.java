package ui.anatomy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import util.StoragePaths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 人体肌群图 JavaFX 冒烟测试（M3 SVG 人体肌群图）。
 *
 * <p>在真实 JavaFX 工具包中构造视图，验证：区域节点数量、数据状态样式类、
 * 图例/免责声明、文字替代（getTextSummary 与文字 TextArea）、可访问文本、
 * 键盘（方向键移动焦点 / Enter 触发）与鼠标点击回调。无显示环境自动跳过。
 */
class BodyMuscleMapViewSmokeTest {

    private static boolean fxReady;

    @BeforeAll
    static void startToolkit() {
        // 隔离数据目录：LanguageManager/AppLog 不应在测试里写真实 %APPDATA%。
        String tmp = System.getProperty("java.io.tmpdir", "target");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new java.io.File(tmp, "anatomy-ui-smoke-data").getAbsolutePath());
        StoragePaths.resetForTesting();
        CountDownLatch started = new CountDownLatch(1);
        try {
            Platform.startup(started::countDown);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException alreadyStartedOrExited) {
            String message = String.valueOf(alreadyStartedOrExited.getMessage());
            if (message.contains("Platform.exit")) {
                fxReady = false;
                return;
            }
            started.countDown();
        } catch (Throwable noDisplay) {
            fxReady = false;
            return;
        }
        try {
            fxReady = started.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fxReady = false;
        }
        if (fxReady) {
            // 关闭最后一个 Stage 时 JavaFX 默认会隐式退出工具包；测试里要连续开多个 Stage，
            // 必须关闭隐式退出，否则同 JVM 中后续测试的 Platform.runLater 永远不执行。
            try {
                Platform.setImplicitExit(false);
            } catch (RuntimeException alreadyShuttingDown) {
                fxReady = false;
            }
        }
    }

    @Test
    void viewRendersStatesLegendAndTextAlternative() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过人体肌群图冒烟测试");
        runOnFx(() -> {
            BodyMapTexts texts = BodyMapTexts.chinese();
            List<MuscleState> states = List.of(
                    BodyMapData.state(BodyMuscle.BACK_LATS, 12, 8, 4, 3, 1),
                    BodyMapData.state(BodyMuscle.CHEST_UPPER, 0, 0, 0, 4, null),
                    BodyMapData.state(BodyMuscle.CARDIO, 30, 30, 0, 0, 2));
            BodyMapModel model = BodyMapData.model(states, "本周", texts);
            BodyMuscleMapView view = new BodyMuscleMapView(model, texts);
            Stage stage = show(view);
            try {
                assertEquals(BodyMuscle.values().length, view.lookupAll(".body-map-muscle").size(),
                        "每个肌群（含有氧辅助区域）都应有一个可交互节点");

                Node lats = node(view, "back.lats");
                assertTrue(lats.getStyleClass().contains("body-map-level-3"), "12 组应为 level 3");
                assertTrue(lats.getStyleClass().contains("body-map-planned"));
                assertTrue(lats.getStyleClass().contains("body-map-recent"), "1 天前应有近期标记");
                assertFalse(lats.getStyleClass().contains("body-map-level-0"));

                Node chest = node(view, "chest.upper");
                assertTrue(chest.getStyleClass().contains("body-map-level-0"), "planned-only 必须显示灰色");
                assertTrue(chest.getStyleClass().contains("body-map-planned"));
                assertTrue(chest.getStyleClass().contains("body-map-planned-only"));
                assertFalse(chest.getStyleClass().contains("body-map-recent"));

                Node shoulders = node(view, "shoulders.front");
                assertTrue(shoulders.getStyleClass().contains("body-map-level-0"));
                assertFalse(shoulders.getStyleClass().contains("body-map-planned"));

                Node cardio = node(view, "cardio");
                assertTrue(cardio.getStyleClass().contains("body-map-aux-shape"));
                assertTrue(cardio.getStyleClass().contains("body-map-level-4"));

                List<String> legend = view.getLegendTexts();
                assertTrue(legend.contains("无数据（灰色）"), "图例必须包含无数据=灰色: " + legend);
                assertTrue(legend.contains("1–5 组"), "图例必须包含 level 区间: " + legend);
                assertTrue(legend.contains("20+ 组"), "图例必须包含最高档: " + legend);
                assertTrue(legend.contains("计划中（未完成）"), "图例必须包含计划中: " + legend);
                assertTrue(legend.contains("近 7 天训练"), "图例必须包含近期训练: " + legend);
                assertTrue(view.getDisclaimerText().contains("医学"), "免责声明必须排除医学结论");
                assertTrue(view.getDisclaimerText().contains("颜色"), "免责声明必须说明颜色仅表示量级");
                assertTrue(view.getDataSourceText().contains("已完成训练组"));
                assertEquals("本周", view.getWindowLabelText());

                String summary = view.getTextSummary();
                for (MuscleState state : model.states()) {
                    assertTrue(summary.contains(texts.muscleLabel(state.muscle())),
                            "文字摘要缺少肌群: " + state.muscleId());
                }
                assertTrue(summary.contains("无数据"), "文字摘要必须表达无数据状态");
                assertTrue(summary.contains("胸") || summary.contains("胸部"), summary);
                TextArea textList = (TextArea) view.lookup(".body-map-text-list");
                assertNotNull(textList, "应提供可展开的文字列表替代");
                assertEquals(collapse(summary), collapse(textList.getText()),
                        "文字列表应与 getTextSummary 内容一致（忽略换行/缩进差异）");

                assertFalse(lats.getAccessibleText().isBlank(), "每个肌群节点应有可访问名称");
                assertTrue(lats.getAccessibleText().contains("背阔肌"), lats.getAccessibleText());
                assertTrue(lats.getAccessibleText().contains("12 组"), lats.getAccessibleText());
                assertTrue(chest.getAccessibleText().contains("无完成组")
                                || chest.getAccessibleText().contains("无数据"),
                        "计划中但无完成组的可访问文本必须明确无完成数据：" + chest.getAccessibleText());
                assertFalse(view.getAccessibleText().isBlank(), "视图整体应有文字替代");
                assertTrue(view.getAccessibleText().contains("无数据"));
            } finally {
                stage.close();
            }
        });
    }

    @Test
    void keyboardAndMouseSelectionFireCallback() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过人体肌群图交互测试");
        runOnFx(() -> {
            BodyMapTexts texts = BodyMapTexts.chinese();
            BodyMuscleMapView view = new BodyMuscleMapView(BodyMapData.emptyModel(texts), texts);
            Stage stage = show(view);
            try {
                List<String> received = new ArrayList<>();
                view.setOnMuscleSelected(received::add);

                List<String> focusOrder = view.getFocusOrder();
                assertEquals(BodyMuscle.values().length, focusOrder.size(),
                        "Tab 顺序应覆盖全部肌群");
                assertEquals("neck", focusOrder.get(0));
                assertEquals("cardio", focusOrder.get(focusOrder.size() - 1));
                for (String muscleId : focusOrder) {
                    assertTrue(BodyMuscle.fromId(muscleId).isPresent());
                }
                assertEquals(BodyMuscle.values().length,
                        new java.util.HashSet<>(focusOrder).size(), "Tab 顺序不能重复");

                Node neck = node(view, "neck");
                neck.requestFocus();
                assertSame(neck, stage.getScene().getFocusOwner(),
                        "窗口应能把焦点放到肌群节点（Tab 顺序起点为颈部）");
                assertTrue(neck.isFocused(), "颈部节点应获得焦点");

                neck.fireEvent(keyEvent(KeyCode.RIGHT));
                Node focusAfterArrow = stage.getScene().getFocusOwner();
                assertNotNull(focusAfterArrow, "方向键后仍应有焦点");
                assertFalse(focusAfterArrow == neck, "方向键应在肌群之间移动焦点");
                assertTrue(focusAfterArrow.getStyleClass().contains("body-map-muscle"),
                        "方向键应把焦点移到另一个肌群节点");

                focusAfterArrow.fireEvent(keyEvent(KeyCode.ENTER));
                assertEquals(1, received.size(), "Enter 应触发一次选择回调");
                String selectedByKeyboard = received.get(0);
                assertNotNull(selectedByKeyboard);
                assertEquals(selectedByKeyboard, view.getSelectedMuscleId());
                Node selectedNode = node(view, selectedByKeyboard);
                assertTrue(selectedNode.getStyleClass().contains("body-map-selected"),
                        "选中节点应带 body-map-selected");

                Node quads = node(view, "legs.quads");
                quads.fireEvent(mouseClickEvent());
                assertEquals("legs.quads", received.get(received.size() - 1),
                        "鼠标点击应回调肌群稳定 id");
                assertEquals("legs.quads", view.getSelectedMuscleId());
                assertTrue(quads.getStyleClass().contains("body-map-selected"));

                quads.fireEvent(keyEvent(KeyCode.SPACE));
                assertEquals("legs.quads", received.get(received.size() - 1),
                        "Space 也应触发选择回调");

                quads.fireEvent(keyEvent(KeyCode.ESCAPE));
                assertNull(view.getSelectedMuscleId(), "Esc 应清除选中");
                assertFalse(quads.getStyleClass().contains("body-map-selected"));

                // 无障碍：所有节点都应为按钮角色且可聚焦。
                for (BodyMuscle muscle : BodyMuscle.values()) {
                    Node muscleNode = node(view, muscle.id());
                    assertTrue(muscleNode.isFocusTraversable(), "肌群节点应可聚焦: " + muscle.id());
                    assertEquals(javafx.scene.AccessibleRole.BUTTON, muscleNode.getAccessibleRole());
                    assertFalse(muscleNode.getAccessibleText().isBlank());
                }
            } finally {
                stage.close();
            }
        });
    }

    // ---------------------------------------------------------------- 工具

    private static Stage show(BodyMuscleMapView view) {
        Stage stage = new Stage();
        stage.setScene(new Scene(view, 900, 900));
        stage.show();
        view.applyCss();
        view.layout();
        return stage;
    }

    private static String collapse(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    private static Node node(BodyMuscleMapView view, String muscleId) {
        return view.findMuscleNode(muscleId)
                .orElseThrow(() -> new AssertionError("找不到肌群节点: " + muscleId));
    }

    private static KeyEvent keyEvent(KeyCode code) {
        return new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, false, false, false);
    }

    private static MouseEvent mouseClickEvent() {
        return new MouseEvent(MouseEvent.MOUSE_CLICKED, 5, 5, 5, 5, MouseButton.PRIMARY, 1,
                false, false, false, false, false, false, false, false, false, false, null);
    }

    private static void runOnFx(ThrowingRunnable action) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(120, TimeUnit.SECONDS), "JavaFX 操作超时");
        if (error.get() != null) {
            if (error.get() instanceof Error javaError) {
                throw javaError;
            }
            if (error.get() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new AssertionError("JavaFX 操作失败", error.get());
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}

