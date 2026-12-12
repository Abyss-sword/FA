import javafx.application.Platform;
import javafx.animation.PauseTransition;
import javafx.scene.Scene;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;
import service.ChartDataService.VolumeDataPoint;
import service.StatisticsService.RollingAverageData;
import java.io.File;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/** 3.2.1 图表轴/单位/图例证据：训练量趋势 + 7 天滚动平均。 */
public final class ChartCapture {
    public static void main(String[] args) throws Exception {
        File out = new File(args[0]);
        out.mkdirs();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.startup(latch::countDown);
        latch.await();
        Platform.runLater(() -> {
            try {
                List<VolumeDataPoint> volumes = new ArrayList<>();
                List<RollingAverageData> rolling = new ArrayList<>();
                double[] values = {1480, 1620, 1310, 1760, 1890, 1720, 2040, 1980, 2210};
                for (int i = 0; i < values.length; i++) {
                    LocalDate date = LocalDate.now().minusDays((values.length - 1 - i) * 2L);
                    volumes.add(new VolumeDataPoint(date, values[i]));
                    rolling.add(new RollingAverageData(date, (values[Math.max(0, i - 1)] + values[i] + values[Math.min(values.length - 1, i + 1)]) / 3.0));
                }
                javafx.scene.Node volumeChart = new ui.chart.VolumeTrendChart().createChart(volumes);
                javafx.scene.Node rollingChart = new ui.chart.ProgressRollingAverageChart().createChart(rolling);
                if (volumeChart instanceof LineChart<?, ?> line) {
                    NumberAxis x = (NumberAxis) line.getXAxis();
                    NumberAxis y = (NumberAxis) line.getYAxis();
                    System.out.println("VOLUME_X_LABEL=" + x.getLabel());
                    System.out.println("VOLUME_X_TICK0=" + x.getTickLabelFormatter().toString(0));
                    System.out.println("VOLUME_Y_LABEL=" + y.getLabel());
                    System.out.println("VOLUME_LEGEND=" + line.isLegendVisible());
                }
                if (rollingChart instanceof LineChart<?, ?> line) {
                    NumberAxis x = (NumberAxis) line.getXAxis();
                    System.out.println("ROLLING_X_LABEL=" + x.getLabel());
                    System.out.println("ROLLING_X_TICK0=" + x.getTickLabelFormatter().toString(0));
                    System.out.println("ROLLING_Y_LABEL=" + ((NumberAxis) line.getYAxis()).getLabel());
                }
                Label title = new Label("进度图表 · 轴使用真实日期与单位");
                title.setStyle("-fx-font-size: 16px; -fx-font-weight: bold; -fx-text-fill: #1F2429;");
                VBox root = new VBox(10, title, volumeChart, rollingChart);
                root.getStyleClass().add("theme-day");
                root.setStyle("-fx-background-color: #F5F3EE; -fx-padding: 18;");
                Scene scene = new Scene(root, 1100, 760);
                Stage stage = new Stage();
                stage.setScene(scene);
                util.UIStyleManager.getInstance().setMainScene(scene);
                stage.show();
                PauseTransition wait = new PauseTransition(Duration.millis(900));
                wait.setOnFinished(e -> {
                    try {
                        scene.getRoot().applyCss();
                        scene.getRoot().layout();
                        javafx.scene.image.WritableImage img = scene.getRoot().snapshot(null, null);
                        javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(img, null), "png",
                                new File(out, "zh-day-charts.png"));
                        System.out.println("CAPTURED zh-day-charts.png");
                    } catch (Exception ex) { ex.printStackTrace(); }
                    Platform.exit();
                });
                wait.play();
            } catch (Throwable t) { t.printStackTrace(); System.exit(2); }
        });
    }
}
