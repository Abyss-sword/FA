package ui;

import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import model.DietEntry;
import model.TrainingPlan;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.RecycleBinService;
import storage.Database;
import storage.DietStorage;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 饮食页：输入错误就地提示且不入库；回车保存；删除后撤销能原样恢复且回收站不留重复快照。 */
class DietOverviewInteractionTest {

    private static boolean fxReady;

    @TempDir
    Path tempDir;

    @BeforeAll
    static void startToolkit() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException already) {
            latch.countDown();
        } catch (Throwable noDisplay) {
            fxReady = false;
            return;
        }
        fxReady = latch.await(15, TimeUnit.SECONDS);
    }

    @BeforeEach
    void prepareData() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @Test
    @DisplayName("快速录入：缺热量时标出输入框并说明，不入库；补上后回车保存")
    void quickAddValidatesInlineThenSavesOnEnter() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        runOnFx(() -> {
            DietOverviewView view = new DietOverviewView(new TrainingPlan("饮食测试"), () -> { });
            Parent root = (Parent) view.getView();
            new Scene(root, 1200, 800);
            // ScrollPane 要等皮肤建好才把内容挂进场景图，之后才能 lookup
            root.applyCss();
            root.layout();
            List<TextField> fields = new ArrayList<>();
            for (javafx.scene.Node node : root.lookupAll(".text-field")) {
                if (node instanceof TextField field) {
                    fields.add(field);
                }
            }
            TextField food = byPrompt(fields, util.LanguageManager.getInstance().getString("diet.home.quick.food"));
            food.setText("燕麦");
            food.fireEvent(new javafx.event.ActionEvent());

            assertEquals(0, new DietStorage().entriesOn(LocalDate.now()).size(), "缺热量时不应入库");
            Label error = (Label) root.lookup(".field-error-text");
            assertTrue(error != null && error.isVisible() && !error.getText().isBlank(), "应就地说明缺什么");
            boolean marked = false;
            for (javafx.scene.Node node : root.lookupAll(".field-invalid")) {
                marked = marked || node instanceof TextField;
            }
            assertTrue(marked, "出错的输入框应被标出");
            assertEquals("燕麦", food.getText(), "报错后已填的内容必须保留");

            TextField calories = (TextField) root.lookup(".field-invalid");
            calories.setText("320");
            calories.fireEvent(new javafx.event.ActionEvent());

            List<DietEntry> saved = new DietStorage().entriesOn(LocalDate.now());
            assertEquals(1, saved.size(), "补上热量后回车应保存一条");
            assertEquals("燕麦", saved.get(0).name());
            assertEquals(320.0, saved.get(0).calories(), 1e-9);
        });
    }

    @Test
    @DisplayName("删除后撤销：记录原样回来，回收站里不留这条的快照")
    void deleteThenUndoRestoresEntry() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        runOnFx(() -> {
            DietStorage storage = new DietStorage();
            LocalDate today = LocalDate.now();
            storage.addEntry(DietEntry.newEntry(today, "lunch", "鸡胸肉米饭", 650, 45, 70, 15,
                    DietEntry.BASIS_PER_100G, 300.0, DietEntry.COMPLETE, DietEntry.PROVENANCE_MANUAL));
            DietEntry stored = storage.entriesOn(today).get(0);
            DietOverviewView view = new DietOverviewView(new TrainingPlan("饮食测试"), () -> { });
            new Scene((Parent) view.getView(), 1200, 800);

            view.deleteEntry(stored);
            assertEquals(0, storage.entriesOn(today).size(), "删除后当天应没有记录");
            assertEquals(1, new RecycleBinService().list().size(), "删除的记录应进回收站");

            view.restoreEntry(stored);
            List<DietEntry> restored = storage.entriesOn(today);
            assertEquals(1, restored.size(), "撤销后记录应回来");
            DietEntry back = restored.get(0);
            assertEquals("鸡胸肉米饭", back.name());
            assertEquals("lunch", back.meal());
            assertEquals(650.0, back.calories(), 1e-9);
            assertEquals(300.0, back.portionGrams(), 1e-9, "份量应原样保留");
            assertEquals(DietEntry.BASIS_PER_100G, back.basis(), "口径应原样保留");
            assertEquals(DietEntry.PROVENANCE_MANUAL, back.provenance(), "来源应原样保留，不变成「复制」");
            assertFalse(back.hasIncompleteNutrition());
            assertEquals(0, new RecycleBinService().list().size(), "撤销后回收站不应再留这条快照");
        });
    }

    private static TextField byPrompt(List<TextField> fields, String prompt) {
        for (TextField field : fields) {
            if (prompt.equals(field.getPromptText())) {
                return field;
            }
        }
        throw new AssertionError("找不到提示为「" + prompt + "」的输入框");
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
}
