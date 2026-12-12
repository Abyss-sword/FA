import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.stage.Stage;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.*;
import java.util.concurrent.CountDownLatch;
import javax.imageio.ImageIO;
import model.TrainingPlan;
import service.*;
import storage.*;
import ui.MainView;
import util.LanguageManager;
import util.StoragePaths;
import util.UIStyleManager;
import util.UiScale;
import util.AppPreferences;
import java.time.LocalDate;

public class UiSnapshots {
  public static void main(String[] a) throws Exception {
    String out = a[0];
    Files.createDirectories(Path.of(out));
    CountDownLatch latch = new CountDownLatch(1);
    Platform.startup(latch::countDown);
    Platform.setImplicitExit(false);
    latch.await();
    Platform.runLater(() -> {
      try {
        TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        VolumeCalculator volume = new VolumeCalculator();
        IntensityCalculator intensity = new IntensityCalculator();
        FatigueEstimator fatigue = new FatigueEstimator();
        InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
        ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
        PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
        TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume, intensity, fatigue, progress);
        MainView view = new MainView(plan, scoring, progress, fatigue, suggestion, risk);
        Scene scene = new Scene(view, 1440, 900);
        Stage stage = new Stage(); stage.setScene(scene); stage.setWidth(1440); stage.setHeight(900); stage.show();
        UIStyleManager styles = UIStyleManager.getInstance();
        styles.setMainScene(scene);
        for (LanguageManager.Language lang : LanguageManager.Language.values()) {
          LanguageManager.getInstance().setCurrentLanguage(lang);
          for (UIStyleManager.UIStyle style : UIStyleManager.UIStyle.values()) {
            styles.setCurrentStyle(style);
            UiScale.applyWithScale(scene, 100);
            scene.getRoot().applyCss(); scene.getRoot().layout();
            save(scene, Path.of(out, "main-" + style.name().toLowerCase() + "-" + lang.name().toLowerCase() + ".png"));
          }
        }
        LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE);
        for (UIStyleManager.UIStyle style : UIStyleManager.UIStyle.values()) {
          styles.setCurrentStyle(style);
          UiScale.applyWithScale(scene, 125);
          scene.getRoot().applyCss(); scene.getRoot().layout();
          save(scene, Path.of(out, "main-" + style.name().toLowerCase() + "-zh_125.png"));
        }
        stage.close(); Platform.exit(); System.exit(0);
      } catch (Throwable t) { t.printStackTrace(); System.exit(2); }
    });
  }
  static void save(Scene scene, Path path) throws Exception {
    WritableImage image = scene.snapshot(null);
    int w=(int)image.getWidth(), h=(int)image.getHeight();
    BufferedImage bimg = new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);
    PixelReader reader = image.getPixelReader();
    for (int y=0;y<h;y++) for (int x=0;x<w;x++) bimg.setRGB(x,y,reader.getArgb(x,y));
    ImageIO.write(bimg,"png",path.toFile());
    System.out.println("SNAP=" + path + " " + w + "x" + h);
  }
}