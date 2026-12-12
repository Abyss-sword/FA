import application.identity.*;
import javafx.application.Platform;
import javafx.animation.PauseTransition;
import javafx.util.Duration;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.WritableImage;
import javafx.scene.robot.Robot;
import javafx.stage.Stage;
import javafx.embed.swing.SwingFXUtils;
import storage.identity.IdentityDatabase;
import util.*;
import java.nio.file.*;
import java.lang.reflect.Method;
import java.util.*;
import javax.imageio.ImageIO;

/** Native screen capture of owned, visible JavaFX windows. No snapshot scaling or image mockups. */
public class ProductionExperienceCapture {
    static Path output;
    static WorkspaceRegistry registry;
    static LocalWorkspace workspace;
    static Dialog<?> dialog;
    static List<String> manifest=new ArrayList<>();
    record Shot(String language,String theme,String page,int tab) {}
    static List<Shot> shots=new ArrayList<>();
    public static void main(String[] args) throws Exception {
        output=Path.of(args[0]);Files.createDirectories(output);
        Path root=Files.createTempDirectory("fa-native-ui-34d-");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,root.toString());
        registry=new WorkspaceRegistry(new IdentityDatabase(root.resolve("identity.db")),root);
        workspace=WorkspaceBootstrap.createDefaultWorkspace(registry,null,"My training");
        for(String language:List.of("CHINESE","ENGLISH")) for(String theme:List.of("DAY_MODE","NIGHT_MODE","COOL_TONE","WARM_TONE")) {
            shots.add(new Shot(language,theme,"welcome",0));shots.add(new Shot(language,theme,"account",0));
        }
        for(int tab=1;tab<6;tab++) for(String language:List.of("CHINESE","ENGLISH"))
            shots.add(new Shot(language,"DAY_MODE","account",tab));
        Platform.startup(()->{Platform.setImplicitExit(false);next(0);});
    }
    static WritableImage documentSnapshot(Dialog<?> dialog) {
        javafx.scene.layout.Region pane=dialog.getDialogPane();
        WritableImage image=new WritableImage((int)Math.ceil(pane.getWidth()),(int)Math.ceil(pane.getHeight()));
        pane.snapshot(new javafx.scene.SnapshotParameters(),image);
        return image;
    }

    static void next(int index) {
        try {
            if(dialog!=null) dialog.close();
            if(index==shots.size()) {
                Files.write(output.resolve("native-manifest.tsv"),manifest);
                System.out.println("NATIVE_SCREENSHOTS="+manifest.size());Platform.exit();return;
            }
            Shot shot=shots.get(index);
            LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.valueOf(shot.language));
            UIStyleManager.getInstance().setCurrentStyle(UIStyleManager.UIStyle.valueOf(shot.theme));
            UIStyleManager.getInstance().setMainScene(null);
            Class<?> type=Class.forName("ui.identity."+(shot.page.equals("welcome")?"WorkspaceLaunchDialog":"AccountCenterDialog"));
            Method factory=shot.page.equals("welcome")?type.getDeclaredMethod("createDialog",javafx.stage.Window.class,WorkspaceRegistry.class)
                :type.getDeclaredMethod("createDialog",javafx.stage.Window.class,WorkspaceRegistry.class,AccountIdentity.class,LocalWorkspace.class);
            factory.setAccessible(true);
            dialog=(Dialog<?>)(shot.page.equals("welcome")?factory.invoke(null,null,registry):factory.invoke(null,null,registry,null,workspace));
            dialog.show();dialog.setWidth(800);dialog.setHeight(600);
            Stage window=(Stage)dialog.getDialogPane().getScene().getWindow();
            window.setX(20);window.setY(20);window.setAlwaysOnTop(true);window.toFront();window.requestFocus();
            var tabs=(TabPane)dialog.getDialogPane().lookup("#account-center-navigation");
            if(tabs!=null) tabs.getSelectionModel().select(shot.tab);
            PauseTransition wait=new PauseTransition(Duration.millis(800));
            wait.setOnFinished(event->{
                try {
                    if(shot.page.equals("welcome")) for(String id:List.of("workspace-launch-login","workspace-launch-enter","workspace-launch-exit")) {
                        Node node=dialog.getDialogPane().lookup("#"+id);
                        if(node==null || !node.isVisible()) throw new IllegalStateException("Missing action: "+id);
                        var b=node.localToScreen(node.getBoundsInLocal());
                        if(b.getMinX()<window.getX() || b.getMaxX()>window.getX()+window.getWidth() ||
                           b.getMinY()<window.getY() || b.getMaxY()>window.getY()+window.getHeight())
                            throw new IllegalStateException("Unreachable action: "+id);
                    }
                    WritableImage image=new Robot().getScreenCapture(null,window.getX(),window.getY(),window.getWidth(),window.getHeight(),false);
                    String name=shot.language+"-"+shot.theme+"-"+shot.page+"-"+shot.tab+".png";
                    ImageIO.write(SwingFXUtils.fromFXImage(image,null),"png",output.resolve(name).toFile());
                    // Screen capture can include third-party always-on-top popups. The scene snapshot is
                    // the authoritative layout evidence: same JavaFX layout/CSS, no foreign window.
                    WritableImage scene=documentSnapshot(dialog);
                    String sceneName=name.replace(".png","-scene.png");
                    ImageIO.write(SwingFXUtils.fromFXImage(scene,null),"png",output.resolve(sceneName).toFile());
                    manifest.add(name+"\tlogical="+window.getWidth()+"x"+window.getHeight()+"\tpixels="+image.getWidth()+"x"+image.getHeight()+"\toutputScale="+window.getOutputScaleX()
                        +"\tscene="+scene.getWidth()+"x"+scene.getHeight());
                    next(index+1);
                } catch(Exception failure) { failure.printStackTrace();System.exit(1); }
            });wait.play();
        } catch(Exception failure) {failure.printStackTrace();System.exit(1);}
    }
}