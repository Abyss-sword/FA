import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcSettings;
import application.cloud.session.CloudAccountCoordinator;
import application.cloud.session.CloudSessionManager;
import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import cloud.support.FakeCloudApiServer;
import cloud.support.FakeIdpServer;
import cloud.support.FreePorts;
import cloud.support.InMemoryTokenStore;
import cloud.support.OidcTestFixtures;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.Labeled;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextInputControl;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.transform.Transform;
import javafx.stage.Stage;
import javafx.util.Duration;
import storage.identity.IdentityDatabase;
import util.LanguageManager;
import util.StoragePaths;
import util.UIStyleManager;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 3.4-C 账号中心视觉审查取证工具。
 *
 * <p>用真实 JavaFX 工具包渲染账号中心三类关键状态：</p>
 * <ul>
 *   <li>local：本地模式（无云协调器，核心功能无需账号）；</li>
 *   <li>signed-in-unbound：已登录云账号但工作区尚未绑定（登录 ≠ 绑定）；</li>
 *   <li>ownership-conflict：工作区已属于另一个云账号（归属冲突）。</li>
 * </ul>
 *
 * <p>每类状态输出 4 主题（day/night/cool/warm） × 中英 × 800×600；另输出高 DPI（2x）
 * 与滚动到下半部分/首启对话框的补充截图。数据全部来自临时目录 + 进程内假 IdP/假 Cloud API，
 * 界面只出现脱敏邮箱（如 t***@example.test），不包含令牌或真实账号。</p>
 *
 * <p>必须使用软件渲染运行（-Dprism.order=sw），并配合 Run-AccountCenterCapture.ps1；
 * 输出目录由参数指定（默认 docs/evidence/3.4-c）。</p>
 */
public class AccountCenterCapture {

    private static final int VIEW_W = 800;
    private static final int VIEW_H = 600;
    private static final Pattern JWT_LIKE = Pattern.compile("eyJ[A-Za-z0-9_-]{16,}");
    private static final Pattern FULL_TEST_EMAIL = Pattern.compile("test@example\\.test");
    private static final Pattern TOKEN_WORD = Pattern.compile(
            "(?i)(bearer\\s+[a-z0-9._-]{10,}|refresh_token|access_token|id_token)");

    private static final List<Step> steps = new ArrayList<>();
    private static final List<String> rows = new ArrayList<>();
    private static final List<String> problems = new ArrayList<>();
    private static Path out;
    private static Path workRoot;
    private static FakeIdpServer idp;
    private static FakeCloudApiServer cloud;
    private static Dialog<?> shownDialog;
    private static DialogPane shownPane;
    private static String current = "startup";
    private static int total;
    private static int failed;
    private static int sensitive;

    private record Scenario(String id, WorkspaceRegistry registry, LocalWorkspace workspace,
                            CloudAccountCoordinator coordinator) {
    }

    private static final class Step {
        private final Runnable action;
        private final long pauseMs;

        private Step(Runnable action, long pauseMs) {
            this.action = action;
            this.pauseMs = pauseMs;
        }
    }

    public static void main(String[] args) throws Exception {
        out = Path.of(args.length > 0 ? args[0] : "docs/evidence/3.4-c");
        Files.createDirectories(out);
        Path data = Files.createTempDirectory("fa-account-center-capture-data-");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        workRoot = Files.createTempDirectory("fa-account-center-capture-work-");

        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(15 * 60 * 1000L);
            } catch (InterruptedException interrupted) {
                return;
            }
            System.out.println("CAPTURE_TIMEOUT at " + current);
            System.exit(3);
        }, "account-center-capture-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();

        idp = FakeIdpServer.start();
        cloud = FakeCloudApiServer.start();
        routeFakeCloud();
        Scenario local = scenario("local", false, false);
        Scenario unbound = scenario("signed-in-unbound", true, false);
        Scenario conflict = scenario("ownership-conflict", true, true);

        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            try {
                plan(local, unbound, conflict);
                runStep(0);
            } catch (Throwable failure) {
                failure.printStackTrace();
                System.exit(2);
            }
        });
    }

    private static void routeFakeCloud() {
        cloud.route("GET", "/v1/workspaces", request ->
                FakeCloudApiServer.Response.json(200, "{\"items\":[]}"));
        cloud.route("GET", "/v1/accounts/me", request ->
                FakeCloudApiServer.Response.json(200,
                        "{\"id\":\"acc-preview\",\"displayName\":\"Test User\","
                                + "\"status\":\"ACTIVE\"}"));
    }

    private static final List<Scenario> scenarioRegistry = new ArrayList<>();

    /**
     * 为每个状态准备独立临时身份库与工作区，绝不使用真实用户数据。
     *
     * <p>云协调器必须绑定同一身份库，才能让「工作区已绑定谁」反映到快照。</p>
     */
    private static Scenario scenario(String id, boolean signedIn, boolean conflict)
            throws IOException {
        Path dir = workRoot.resolve(id);
        Files.createDirectories(dir);
        IdentityDatabase database = new IdentityDatabase(dir.resolve("identity.db"));
        database.initialize();
        WorkspaceRegistry registry = new WorkspaceRegistry(database, dir);
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null,
                "Visual Review Workspace");
        CloudAccountCoordinator coordinator = null;
        if (signedIn) {
            InMemoryTokenStore store = new InMemoryTokenStore();
            OidcSettings settings = oidcSettings();
            CloudSessionManager session = new CloudSessionManager(settings,
                    new OidcClient(settings, HttpClientHolder.client(), Clock.systemUTC()),
                    store, Clock.systemUTC());
            session.signIn(OidcTestFixtures.autoApproveBrowser());
            coordinator = new CloudAccountCoordinator(registry, session, store);
        }
        if (conflict) {
            AccountIdentity owner = registry.createAccount(AccountIdentity.KIND_CLOUD,
                    "Y Owner", "y.owner@example.test", "subject-y", "http://issuer-y.example");
            registry.bindCloudAccountOwner(owner.id(), workspace.id());
        }
        Scenario scenario = new Scenario(id, registry, workspace, coordinator);
        scenarioRegistry.add(scenario);
        return scenario;
    }

    private static OidcSettings oidcSettings() {
        int port = FreePorts.freePort();
        return new OidcSettings(
                idp.issuerUri(),
                "fitnessanalyzer-desktop",
                java.net.URI.create("http://127.0.0.1:" + port + "/callback"),
                java.net.URI.create("http://127.0.0.1:" + port + "/logout"),
                List.of("openid", "profile", "email"),
                cloud.baseUri(),
                "fitnessanalyzer-cloud-api",
                java.time.Duration.ofSeconds(3),
                java.time.Duration.ofSeconds(8),
                2,
                java.time.Duration.ofMinutes(5));
    }

    /** 延迟初始化 HttpClient，避免类初始化顺序问题。 */
    private static final class HttpClientHolder {
        private static final java.net.http.HttpClient CLIENT = java.net.http.HttpClient.newHttpClient();

        static java.net.http.HttpClient client() {
            return CLIENT;
        }
    }

    private static void plan(Scenario local, Scenario unbound, Scenario conflict) {
        String[][] langs = {{"zh", "CHINESE"}, {"en", "ENGLISH"}};
        String[][] themes = {{"day", "DAY_MODE"}, {"night", "NIGHT_MODE"},
                {"cool", "COOL_TONE"}, {"warm", "WARM_TONE"}};
        Scenario[] scenarios = {local, unbound, conflict};
        for (String[] lang : langs) {
            for (String[] theme : themes) {
                for (Scenario scenario : scenarios) {
                    String base = "account-center-" + scenario.id() + "-" + lang[0] + "-"
                            + theme[0] + "-800x600";
                    steps.add(new Step(() -> applyTheme(lang, theme), 260));
                    steps.add(new Step(() -> openAccountCenter(scenario), 120));
                    steps.add(new Step(null, 1400));
                    steps.add(new Step(() -> verifyScenario(scenario), 40));
                    steps.add(new Step(() -> capture(base, 1.0, null, false), 120));
                    if ("day".equals(theme[0]) && "zh".equals(lang[0])) {
                        steps.add(new Step(() -> capture(base + "-lower", 1.0,
                                "account-center-section-devices", false), 80));
                    }
                    if (!"local".equals(scenario.id())
                            && ("day".equals(theme[0]) || "night".equals(theme[0]))) {
                        String focus = "signed-in-unbound".equals(scenario.id())
                                ? "account-center-cloud-unbound"
                                : "account-center-cloud-conflict";
                        steps.add(new Step(() -> capture(base + "-binding", 1.0, focus, false), 80));
                    }
                    if ("day".equals(theme[0]) || "night".equals(theme[0])) {
                        steps.add(new Step(() -> capture(base + "-2x", 2.0, null, false), 80));
                    }
                    steps.add(new Step(AccountCenterCapture::closeStage, 60));
                }
            }
        }

        // 首启/本地模式对话框（真实创建路径），day/night × 中英
        for (String[] lang : langs) {
            for (String[] theme : new String[][]{{"day", "DAY_MODE"}, {"night", "NIGHT_MODE"}}) {
                String base = "workspace-launch-" + lang[0] + "-" + theme[0];
                steps.add(new Step(() -> applyTheme(lang, theme), 260));
                steps.add(new Step(() -> openLaunchDialog(local.registry()), 120));
                steps.add(new Step(() -> capture(base, 1.0, null, true), 80));
                steps.add(new Step(AccountCenterCapture::closeStage, 60));
            }
        }
    }

    private static void runStep(int index) {
        if (index >= steps.size()) {
            finish();
            return;
        }
        Step step = steps.get(index);
        try {
            if (step.action != null) {
                step.action.run();
            }
        } catch (Throwable failure) {
            failed++;
            problems.add("STEP_FAILED " + current + " " + failure);
            failure.printStackTrace();
        }
        PauseTransition pause = new PauseTransition(Duration.millis(step.pauseMs));
        pause.setOnFinished(event -> runStep(index + 1));
        pause.play();
    }

    private static void applyTheme(String[] lang, String[] theme) {
        current = lang[0] + "/" + theme[0];
        LanguageManager.getInstance().setCurrentLanguage(
                LanguageManager.Language.valueOf(lang[1]));
        UIStyleManager.getInstance().setCurrentStyle(UIStyleManager.UIStyle.valueOf(theme[1]));
        UIStyleManager.getInstance().setMainScene(null);
    }

    private static void openAccountCenter(Scenario scenario) {
        closeStage();
        try {
            Class<?> dialogClass = Class.forName("ui.identity.AccountCenterDialog");
            Method create = dialogClass.getDeclaredMethod("createDialog", javafx.stage.Window.class,
                    WorkspaceRegistry.class, AccountIdentity.class, LocalWorkspace.class,
                    CloudAccountCoordinator.class);
            create.setAccessible(true);
            Object dialog = create.invoke(null, null, scenario.registry(), null,
                    scenario.workspace(), scenario.coordinator());
            showDialog((Dialog<?>) dialog);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("无法构造账号中心对话框", failure);
        }
    }

    private static void openLaunchDialog(WorkspaceRegistry registry) {
        closeStage();
        try {
            Class<?> dialogClass = Class.forName("ui.identity.WorkspaceLaunchDialog");
            Method create = dialogClass.getDeclaredMethod("createDialog",
                    javafx.stage.Window.class, WorkspaceRegistry.class);
            create.setAccessible(true);
            Object dialog = create.invoke(null, null, registry);
            showDialog((Dialog<?>) dialog);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("无法构造首启对话框", failure);
        }
    }

    private static void showDialog(Dialog<?> dialog) {
        DialogPane pane = dialog.getDialogPane();
        pane.setPrefSize(VIEW_W, VIEW_H);
        shownDialog = dialog;
        shownPane = pane;
        dialog.show();
        dialog.setWidth(VIEW_W);
        dialog.setHeight(VIEW_H);
        pane.applyCss();
        pane.layout();
        checkSensitiveText(pane);
    }

    private static void verifyScenario(Scenario scenario) {
        if (shownPane == null) {
            return;
        }
        String state = scenario.id();
        if ("local".equals(state)) {
            requireVisible("account-center-local-mode-note", true);
            requireVisible("account-center-cloud-message", true);
        } else if ("signed-in-unbound".equals(state)) {
            requireVisible("account-center-cloud-unbound", true);
            requireVisible("account-center-cloud-bound-self", false);
            requireVisible("account-center-cloud-conflict", false);
        } else {
            requireVisible("account-center-cloud-conflict", true);
            Label conflict = (Label) findById(shownPane, "account-center-cloud-conflict-message");
            if (conflict == null || conflict.getText() == null
                    || !conflict.getText().contains("Y***")) {
                problems.add("STATE_INVALID conflict owner missing: "
                        + (conflict == null ? "null" : conflict.getText()));
                failed++;
            }
            requireVisible("account-center-cloud-bind-account", false);
        }
    }

    private static void requireVisible(String id, boolean expected) {
        Node node = findById(shownPane, id);
        if (node == null) {
            problems.add("NODE_MISSING " + id + " at " + current);
            failed++;
            return;
        }
        if (node.isManaged() != expected) {
            problems.add("NODE_STATE " + id + " managed=" + node.isManaged()
                    + " expected=" + expected + " at " + current);
            failed++;
        }
    }

    private static void capture(String name, double scale, String focusId, boolean fullBounds) {
        if (shownPane == null) {
            problems.add("CAPTURE_WITHOUT_PANE " + name);
            failed++;
            return;
        }
        if (shownDialog != null) {
            shownDialog.setWidth(VIEW_W);
            shownDialog.setHeight(VIEW_H);
        }
        if (focusId != null) {
            scrollToNode(focusId);
        } else {
            ScrollPane scroll = findScrollPane(shownPane);
            if (scroll != null) {
                scroll.setVvalue(0);
            }
        }
        shownPane.applyCss();
        shownPane.layout();
        javafx.scene.SnapshotParameters parameters = new javafx.scene.SnapshotParameters();
        if (scale == 1.0) {
            javafx.geometry.Bounds layout = shownPane.getLayoutBounds();
            double viewWidth = fullBounds ? layout.getWidth() : VIEW_W;
            double viewHeight = fullBounds ? layout.getHeight() : VIEW_H;
            parameters.setViewport(new javafx.geometry.Rectangle2D(0, 0, viewWidth, viewHeight));
        } else {
            // 高 DPI：用 2x 变换渲染完整节点（含阴影边距），输出为实际逻辑尺寸的 2 倍。
            parameters.setTransform(Transform.scale(scale, scale));
        }
        WritableImage image = shownPane.snapshot(parameters, null);
        Path file = out.resolve(name + ".png");
        try {
            ImageIO.write(SwingFXUtils.fromFXImage(image, null), "png", file.toFile());
        } catch (IOException failure) {
            failed++;
            problems.add("WRITE_FAILED " + name + " " + failure);
            return;
        }
        PixelStats stats = pixelStats(image);
        total++;
        if (stats.uniqueColors() < 40 || stats.meanBrightness() < 12
                || stats.meanBrightness() > 248 || stats.stdDev() < 3.0) {
            failed++;
            problems.add("BLANK_OR_FLAT " + name + " colors=" + stats.uniqueColors()
                    + " mean=" + stats.meanBrightness() + " std=" + stats.stdDev());
        }
        rows.add(String.join("\t", name + ".png", name, current,
                VIEW_W + "x" + VIEW_H, String.valueOf(scale),
                String.valueOf(image.getWidth()), String.valueOf(image.getHeight()),
                String.valueOf(stats.uniqueColors()),
                String.format(Locale.ROOT, "%.1f", stats.meanBrightness())));
    }

    private static void checkSensitiveText(Node root) {
        for (String text : texts(root)) {
            if (text == null || text.isBlank()) {
                continue;
            }
            if (JWT_LIKE.matcher(text).find() || TOKEN_WORD.matcher(text).find()
                    || FULL_TEST_EMAIL.matcher(text).find()) {
                sensitive++;
                failed++;
                problems.add("SENSITIVE_TEXT " + current + " " + shorten(text));
            }
        }
    }

    private static List<String> texts(Node root) {
        List<String> values = new ArrayList<>();
        collectTexts(root, values);
        return values;
    }

    private static void collectTexts(Node node, List<String> values) {
        if (node == null || !node.isVisible()) {
            return;
        }
        if (node instanceof Labeled labeled && labeled.getText() != null) {
            values.add(labeled.getText());
        } else if (node instanceof TextInputControl input && input.getText() != null) {
            values.add(input.getText());
        }
        if (node instanceof ScrollPane scroll) {
            collectTexts(scroll.getContent(), values);
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                collectTexts(child, values);
            }
        }
    }

    private static Node findById(Node node, String id) {
        if (node == null) {
            return null;
        }
        if (id.equals(node.getId())) {
            return node;
        }
        if (node instanceof ScrollPane scroll) {
            Node found = findById(scroll.getContent(), id);
            if (found != null) {
                return found;
            }
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                Node found = findById(child, id);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static ScrollPane findScrollPane(Node node) {
        if (node == null) {
            return null;
        }
        if (node instanceof ScrollPane scroll) {
            return scroll;
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                ScrollPane found = findScrollPane(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void scrollToNode(String id) {
        ScrollPane scroll = findScrollPane(shownPane);
        Node target = findById(shownPane, id);
        if (scroll == null || target == null || scroll.getContent() == null) {
            return;
        }
        javafx.geometry.Bounds sceneBounds = target.localToScene(target.getBoundsInLocal());
        javafx.geometry.Bounds contentBounds = scroll.getContent().sceneToLocal(sceneBounds);
        double contentHeight = scroll.getContent().getBoundsInLocal().getHeight();
        double viewportHeight = scroll.getViewportBounds().getHeight();
        double max = contentHeight - viewportHeight;
        if (max <= 1) {
            return;
        }
        double value = (contentBounds.getMinY() - 96) / max;
        scroll.setVvalue(Math.max(0, Math.min(1, value)));
    }

    private static void closeStage() {
        if (shownDialog != null) {
            shownDialog.close();
            shownDialog = null;
        }
        shownPane = null;
    }

    private record PixelStats(int uniqueColors, double meanBrightness, double stdDev) {
    }

    private static PixelStats pixelStats(WritableImage image) {
        PixelReader reader = image.getPixelReader();
        int width = (int) image.getWidth();
        int height = (int) image.getHeight();
        Set<Integer> colors = new HashSet<>();
        double sum = 0;
        double squareSum = 0;
        int count = 0;
        int stepX = Math.max(1, width / 220);
        int stepY = Math.max(1, height / 180);
        for (int y = 0; y < height; y += stepY) {
            for (int x = 0; x < width; x += stepX) {
                Color color = reader.getColor(x, y);
                colors.add((int) (color.getRed() * 31) << 16
                        | (int) (color.getGreen() * 31) << 8
                        | (int) (color.getBlue() * 31));
                double brightness = (color.getRed() * 0.299 + color.getGreen() * 0.587
                        + color.getBlue() * 0.114) * 255.0;
                sum += brightness;
                squareSum += brightness * brightness;
                count++;
            }
        }
        double mean = count == 0 ? 0 : sum / count;
        double variance = count == 0 ? 0 : Math.max(0, squareSum / count - mean * mean);
        return new PixelStats(colors.size(), mean, Math.sqrt(variance));
    }

    private static void finish() {
        closeStage();
        try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(
                out.resolve("manifest.tsv"), StandardCharsets.UTF_8))) {
            writer.println("file\tname\tlanguage/theme\tviewport\tscale\twidth\theight"
                    + "\tuniqueColors\tmeanBrightness");
            for (String row : rows) {
                writer.println(row);
            }
        } catch (IOException failure) {
            failure.printStackTrace();
        }
        for (Scenario scenario : scenarioRegistry) {
            if (scenario.coordinator() != null) {
                scenario.coordinator().close();
            }
        }
        for (String problem : problems) {
            System.out.println("PROBLEM=" + problem);
        }
        System.out.println("TOTAL=" + total);
        System.out.println("FAILED=" + failed);
        System.out.println("SENSITIVE=" + sensitive);
        System.out.println("OUT=" + out.toAbsolutePath());
        if (idp != null) {
            idp.close();
        }
        if (cloud != null) {
            cloud.close();
        }
        Platform.exit();
        System.exit(failed == 0 ? 0 : 1);
    }

    private static String shorten(String text) {
        String flat = text.replace('\n', ' ').strip();
        return flat.length() <= 60 ? flat : flat.substring(0, 60) + "...";
    }
}
