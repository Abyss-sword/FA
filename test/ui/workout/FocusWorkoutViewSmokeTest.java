package ui.workout;

import application.workout.WorkoutSessionModel;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ui.AlertSink;
import util.StoragePaths;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 专注训练视图冒烟测试（M1-06）。
 *
 * <p>在真实 JavaFX 工具包中构造内容节点，验证动作队列、组行（重量/次数/RIR/RPE 输入、
 * 完成按钮与「更多」菜单）、底部休息条能正常构建，以及回车记录一组、就地报错、自动切到
 * 下一个动作这三条交互；不显示模态窗口（避免阻塞 JUnit），无显示环境自动跳过。
 */
class FocusWorkoutViewSmokeTest {

    private static boolean fxReady;

    @BeforeAll
    static void startToolkit() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File("target/focus-smoke-data").getAbsolutePath());
        StoragePaths.resetForTesting();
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
        // 不关闭工具包：同一 JVM 里其它 JavaFX 冒烟测试（如 MainViewSmokeTest）还要复用。
    }

    @Test
    void viewBuildsQueueSetRowsAndRestBar() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过专注训练视图冒烟测试");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = new TrainingPlan("冒烟计划");
                plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
                plan.setPlannedSets("卧推", List.of(new TrainingSet(60, 10), new TrainingSet(62.5, 8)));
                WorkoutSessionModel model = WorkoutSessionModel.fromPlan(plan, null,
                        LocalDate.of(2026, 11, 29));
                model.completeSet(model.entriesFor("卧推").get(0).id(), 60, 10, null, null);

                FocusWorkoutView view = newFocusWorkoutView(plan, sink(), new MemoryDraftStore(), model);
                Node root = (Node) invoke(view, "buildContent", new Class<?>[0]);
                assertTrue(root instanceof BorderPane, "内容根节点应为 BorderPane");
                assertNotNull(((BorderPane) root).getTop(), "应有顶栏（标题/进度/保存/退出）");
                assertNotNull(((BorderPane) root).getBottom(), "应有固定底部休息条");
                invoke(view, "refreshAll", new Class<?>[0]);

                VBox queueBox = (VBox) field(view, "queueBox");
                assertEquals(1, queueBox.getChildren().size(), "动作队列应有 1 个动作");
                assertTrue(queueBox.lookupAll(".modern-button").size() >= 1, "动作队列项应是按钮");

                VBox setsBox = (VBox) field(view, "setsBox");
                assertEquals(2, setsBox.getChildren().size(), "当前动作应有 2 行组");
                assertEquals(2, setsBox.lookupAll(".focus-set-row").size(), "组行应带 focus-set-row 样式");
                for (Node row : setsBox.getChildren()) {
                    assertTrue(row instanceof Parent, "组行应是 Parent");
                    Parent parent = (Parent) row;
                    assertEquals(4, parent.lookupAll(".text-field").size(),
                            "每组应有重量/次数/RIR/RPE 四个输入框");
                }
                // 底部固定条：添加一组 + 休息倒计时 + 开始/跳过休息 + 会话 RPE
                Node bottom = ((BorderPane) root).getBottom();
                assertTrue(bottom.lookupAll(".text-field").size() >= 1, "底部应有会话 RPE 输入框");
                assertTrue(bottom.lookupAll(".modern-button").size() >= 3,
                        "底部应有添加一组/开始休息/跳过休息按钮");
                assertNotNull(bottom.lookup(".focus-rest-countdown"), "休息倒计时应使用大号样式");
                // 第 1 组已完成，所以第 2 组是当前组：只有它被突出，且只有它的完成按钮是主按钮
                assertEquals(1, setsBox.lookupAll(".focus-set-row-current").size(), "应恰好突出一组当前组");
                assertTrue(setsBox.getChildren().get(1).getStyleClass().contains("focus-set-row-current"),
                        "第一组完成后，当前组应是第二组");
                assertEquals(1, setsBox.lookupAll(".button-primary").size(), "组列表里只有当前组的完成按钮是主按钮");
                assertEquals(2, setsBox.lookupAll(".focus-set-more").size(), "每组有一个「更多」菜单");
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(30, TimeUnit.SECONDS), "专注训练视图构造超时");
        assertNull(error.get(), error.get() == null ? "" : error.get().toString());
    }

    @Test
    void enterCompletesSetStartsRestAndMovesOn() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过专注训练交互测试");
        runOnFx(() -> {
            TrainingPlan plan = new TrainingPlan("回车流计划");
            plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
            plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
            plan.setPlannedSets("卧推", List.of(new TrainingSet(60, 10)));
            plan.setPlannedSets("深蹲", List.of(new TrainingSet(80, 5)));
            WorkoutSessionModel model = WorkoutSessionModel.fromPlan(plan, null, LocalDate.of(2026, 12, 1));
            MemoryDraftStore drafts = new MemoryDraftStore();
            FocusWorkoutView view = newFocusWorkoutView(plan, failingSink(), drafts, model);
            invoke(view, "buildContent", new Class<?>[0]);
            invoke(view, "refreshAll", new Class<?>[0]);
            VBox setsBox = (VBox) field(view, "setsBox");

            assertEquals("卧推", model.currentExerciseName());
            List<TextField> fields = textFields(setsBox.getChildren().get(0));
            assertEquals("60", fields.get(0).getText(), "重量应按计划预填");
            assertEquals("10", fields.get(1).getText(), "次数应按计划预填");

            // 在次数框里按回车 = 完成这一组
            fields.get(1).fireEvent(new javafx.event.ActionEvent());

            assertEquals(1, model.completedSetCount(), "回车应记录一组");
            assertTrue(model.isResting(System.currentTimeMillis()), "完成一组后应自动开始休息");
            assertNotNull(drafts.payload, "完成一组后应立即保存草稿");
            assertEquals("深蹲", model.currentExerciseName(), "当前动作做完后应自动切到下一个动作");
            assertEquals(1, setsBox.lookupAll(".focus-set-row-current").size(), "下一个动作的第一组应成为当前组");
            Label message = (Label) field(view, "messageLabel");
            assertTrue(message.isVisible() && message.getText().contains("深蹲"), "应提示接下来做哪个动作");

            textFields(setsBox.getChildren().get(0)).get(1).fireEvent(new javafx.event.ActionEvent());
            assertEquals(2, model.completedSetCount());
            Button save = (Button) field(view, "saveButton");
            assertTrue(save.getStyleClass().contains("button-primary"), "全部做完后「保存并结束」应成为主按钮");
        });
    }

    @Test
    void invalidRepsShowsInlineErrorWithoutDialog() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过专注训练交互测试");
        runOnFx(() -> {
            TrainingPlan plan = new TrainingPlan("校验计划");
            plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
            plan.setPlannedSets("卧推", List.of(new TrainingSet(60, 10)));
            WorkoutSessionModel model = WorkoutSessionModel.fromPlan(plan, null, LocalDate.of(2026, 12, 1));
            // 弹窗回调一旦被调用就让测试失败：输入错误必须就地提示
            FocusWorkoutView view = newFocusWorkoutView(plan, failingSink(), new MemoryDraftStore(), model);
            invoke(view, "buildContent", new Class<?>[0]);
            invoke(view, "refreshAll", new Class<?>[0]);
            VBox setsBox = (VBox) field(view, "setsBox");
            Node row = setsBox.getChildren().get(0);
            List<TextField> fields = textFields(row);

            fields.get(1).setText("abc");
            fields.get(1).fireEvent(new javafx.event.ActionEvent());

            assertEquals(0, model.completedSetCount(), "次数无效时不应记录");
            assertTrue(fields.get(1).getStyleClass().contains("field-invalid"), "出错的输入框应被标出");
            Label error = (Label) row.lookup(".focus-set-error");
            assertTrue(error.isVisible() && !error.getText().isBlank(), "应在该组下方说明哪里填错了");

            fields.get(1).setText("8");
            assertTrue(!fields.get(1).getStyleClass().contains("field-invalid"), "改了内容后标记应消失");
            assertTrue(!error.isVisible(), "改了内容后错误说明应消失");
            fields.get(1).fireEvent(new javafx.event.ActionEvent());
            assertEquals(1, model.completedSetCount(), "改正后回车应能记录");
        });
    }

    @Test
    void outOfRangeSessionRpeIsReportedNotSilentlyDropped() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过专注训练交互测试");
        runOnFx(() -> {
            TrainingPlan plan = new TrainingPlan("RPE 计划");
            plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
            plan.setPlannedSets("卧推", List.of(new TrainingSet(60, 10)));
            WorkoutSessionModel model = WorkoutSessionModel.fromPlan(plan, null, LocalDate.of(2026, 12, 1));
            model.completeSet(model.entriesFor("卧推").get(0).id(), 60, 10, null, null);
            FocusWorkoutView view = newFocusWorkoutView(plan, failingSink(), new MemoryDraftStore(), model);
            invoke(view, "buildContent", new Class<?>[0]);
            invoke(view, "refreshAll", new Class<?>[0]);
            TextField sessionRpe = (TextField) field(view, "sessionRpeField");
            sessionRpe.setText("15");

            // 校验不过时在碰到对话框之前就返回，所以这里不需要真的显示对话框
            invoke(view, "finishSession", new Class<?>[0]);

            assertTrue(sessionRpe.getStyleClass().contains("field-invalid"), "越界的 RPE 应被标出");
            Label message = (Label) field(view, "messageLabel");
            assertTrue(message.isVisible() && message.getText().contains("1"), "应说明有效范围");
            assertEquals(Boolean.FALSE, field(view, "resultReady"), "校验不过时不应结束训练");
        });
    }

    private static List<TextField> textFields(Node row) {
        List<TextField> fields = new java.util.ArrayList<>();
        collect(row, fields);
        return fields;
    }

    private static void collect(Node node, List<TextField> out) {
        if (node instanceof TextField field) {
            out.add(field);
        } else if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                collect(child, out);
            }
        }
    }

    private interface FxBody {
        void run() throws Exception;
    }

    private static void runOnFx(FxBody body) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                body.run();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(30, TimeUnit.SECONDS), "FX 线程执行超时");
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
    }

    /** 专注训练里的输入校验不应再走弹窗：被调用即失败。 */
    private static AlertSink failingSink() {
        return (type, titleKey, messageKey, args) -> {
            throw new AssertionError("不应弹窗：" + messageKey);
        };
    }

    private static AlertSink sink() {
        return (type, titleKey, messageKey, args) -> {
        };
    }

    /** 内存草稿：冒烟测试不落盘。 */
    private static final class MemoryDraftStore implements DraftStore {
        String payload;

        @Override
        public void save(String key, String payload) {
            this.payload = payload;
        }

        @Override
        public Optional<String> load(String key) {
            return Optional.ofNullable(payload);
        }

        @Override
        public void clear(String key) {
            payload = null;
        }
    }

    /** 反射调用包内私有构造与方法：只为冒烟验证，不暴露给生产代码。 */
    private static FocusWorkoutView newFocusWorkoutView(TrainingPlan plan, AlertSink sink,
                                                        DraftStore draftStore,
                                                        WorkoutSessionModel model) throws Exception {
        Constructor<FocusWorkoutView> constructor = FocusWorkoutView.class.getDeclaredConstructor(
                Scene.class, TrainingPlan.class, AlertSink.class, DraftStore.class,
                WorkoutSessionModel.class, application.workout.WorkoutLaunchContext.class,
                String.class, String.class, boolean.class);
        constructor.setAccessible(true);
        application.workout.WorkoutLaunchContext context =
                application.workout.WorkoutLaunchContext.free(plan.getName(), model.date());
        return constructor.newInstance(null, plan, sink, draftStore, model, context,
                context.draftKey(), null, false);
    }

    private static Object invoke(FocusWorkoutView view, String methodName,
                                 Class<?>[] parameterTypes) throws Exception {
        Method method = FocusWorkoutView.class.getDeclaredMethod(methodName, parameterTypes);
        method.setAccessible(true);
        return method.invoke(view);
    }

    private static Object field(FocusWorkoutView view, String fieldName) throws Exception {
        Field field = FocusWorkoutView.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(view);
    }
}
