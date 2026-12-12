import javafx.application.Platform;
import javafx.animation.PauseTransition;
import javafx.scene.*;
import javafx.scene.control.SplitPane;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.util.Duration;
import model.*;
import ui.*;
import storage.*;
import java.io.File;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CountDownLatch;

public class LayoutDebug {
    public static void main(String[] args) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        Platform.runLater(() -> {
            try {
                Database.initialize();
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                TrainingSession session = new TrainingSession(LocalDate.of(2026, 11, 30));
                for (int i = 0; i < 3; i++) {
                    TrainingSet set = new TrainingSet(60 + i * 10, 8);
                    set.setState(TrainingSet.STATE_COMPLETED);
                    session.addRecord(new TrainingRecord(plan.getExercises().get(i), List.of(set), 8.0, 0));
                }
                TutorialView(); // no-op guard
                var view = new RecordTableView(() -> { }, () -> { }, () -> { }, () -> { }, () -> { }, () -> { }, s -> { });
                TrainingRecordRow row = new TrainingRecordRow("推", "2026年11月30日", "深蹲, 卧推", 8.0, 2985, session, 0);
                view.getItems().add(row);
                Node root = view.createView();
                StackPane wrap = new StackPane(root);
                wrap.getStyleClass().add("theme-day");
                Scene scene = new Scene(wrap, 1440, 900);
                Stage stage = new Stage();
                stage.setScene(scene);
                stage.show();
                util.UIStyleManager.getInstance().setMainScene(scene);
                view.ensureSelection();
                PauseTransition wait = new PauseTransition(Duration.millis(700));
                wait.setOnFinished(e -> {
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                    SplitPane split = (SplitPane) scene.getRoot().lookup(".training-split");
                    if (split != null) {
                        System.out.println("DIV=" + Arrays.toString(split.getDividerPositions()));
                        System.out.println("SPLIT_W=" + split.getWidth());
                        for (Node child : split.getItems()) {
                            System.out.println("CHILD_W=" + child.getLayoutBounds().getWidth() + " MIN=" + ((Region) child).getMinWidth());
                        }
                    }
                    try {
                        javafx.scene.image.WritableImage img = scene.getRoot().snapshot(null, null);
                        javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(img, null),
                                "png", new File(".oil-ui/3.2.2/debug-record.png"));
                    } catch (Exception ex) { ex.printStackTrace(); }
                    Platform.exit();
                });
                wait.play();
            } catch (Throwable t) { t.printStackTrace(); System.exit(2); }
        });
    }
    static void TutorialView() { }
}
