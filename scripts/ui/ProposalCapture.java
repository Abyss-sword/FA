import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import model.*;
import storage.*;
import util.StoragePaths;
import java.io.File;
import java.lang.reflect.*;
import java.util.concurrent.CountDownLatch;

public class ProposalCapture {
    public static void main(String[] args) throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        Platform.runLater(() -> {
            try {
                System.setProperty("fitnessanalyzer.dataDir", new File("target/proposal-capture-data").getAbsolutePath());
                StoragePaths.resetForTesting();
                Database.resetForTesting();
                Database.initialize();
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
                // 直接写入一条待确认提案快照：这里只验证 UI 的前后对照，不触发日程校验/写业务数据
                String id = "p-demo-" + System.currentTimeMillis();
                String payload = new application.ProposalService.ScheduleAdjustment("w-demo", "深蹲", 60.0, 62.5, 1, null).toJson();
                new storage.ProposalStorage().save(new storage.ProposalStorage.StoredProposal(
                        id, null,
                        application.ProposalService.KIND_SCHEDULE_WEIGHT, payload,
                        storage.ProposalStorage.sha256(payload), 1L,
                        storage.ProposalStorage.STATE_AWAITING,
                        java.time.Instant.now().toString(), null, null, null, null));
                ui.agent.AgentChatPanel panel = new ui.agent.AgentChatPanel(plan, () -> null, () -> { });
                Parent root = (Parent) panel.createView();
                Scene scene = new Scene(root, 920, 720);
                util.UIStyleManager.getInstance().setMainScene(scene);
                Stage stage = new Stage();
                stage.setScene(scene);
                stage.show();
                root.applyCss();
                root.layout();

                Method bubble = ui.agent.AgentChatPanel.class.getDeclaredMethod("addAiBubble", String.class);
                bubble.setAccessible(true);
                VBox answer = (VBox) bubble.invoke(panel, "我来给深蹲加一点重量，请确认。");
                Field current = ui.agent.AgentChatPanel.class.getDeclaredField("currentAnswer");
                current.setAccessible(true);
                current.set(panel, answer);

                Method add = ui.agent.AgentChatPanel.class.getDeclaredMethod("addProposalCard", agent.AgentEvent.class);
                add.setAccessible(true);
                add.invoke(panel, agent.AgentEvent.of("s-demo", agent.AgentEvent.Type.PROPOSAL,
                        "把深蹲从 60 kg 调整到 62.5 kg（提案 " + id + "）", "propose_schedule_weight",
                        "{\"proposalId\":\"" + id + "\"}"));
                root.applyCss();
                root.layout();
                VBox card = (VBox) answer.getChildren().get(answer.getChildren().size() - 1);
                card.setPrefWidth(720);
                card.applyCss();
                card.layout();
                javafx.scene.image.WritableImage img = card.snapshot(null, null);
                javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(img, null), "png",
                        new File(".oil-ui/3.2/capture-final-round3/proposal-diff.png"));
                System.out.println("PROPOSAL_ID=" + id);
                Platform.exit();
            } catch (Throwable t) {
                t.printStackTrace();
                System.exit(2);
            }
        });
    }
}
