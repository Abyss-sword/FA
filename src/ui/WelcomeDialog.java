package ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import util.AppPreferences;
import util.LanguageManager;

/**
 * 紧凑的欢迎页：一屏说清产品能做什么，底部「开始使用」始终可见。
 */
public final class WelcomeDialog {

    /** 首启三路（M1-09）：建立计划 / 导入历史 / 直接开始记录；NONE 表示仅关闭。 */
    public enum Route {
        NONE, CREATE_PLAN, IMPORT_HISTORY, START_RECORDING
    }

    private WelcomeDialog() {
    }

    private enum Mode { FIRST_RUN, DAILY, UPDATE }

    public static Route show(Stage owner) {
        if (owner == null) {
            return Route.NONE;
        }
        boolean setupDone = AppPreferences.getBoolean(AppPreferences.SETUP_COMPLETED, false);
        boolean welcomeEnabled = AppPreferences.getBoolean(AppPreferences.WELCOME_SHOW_ON_STARTUP, true);
        String lastSeen = AppPreferences.getString(AppPreferences.LAST_SEEN_VERSION, "");
        Mode mode = !setupDone ? Mode.FIRST_RUN
                : (!util.AppInfo.VERSION.equals(lastSeen) ? Mode.UPDATE : Mode.DAILY);
        // 日常欢迎可被用户关闭；版本更新说明和首次启动仍各出现一次
        if (mode == Mode.DAILY && !welcomeEnabled) {
            return Route.NONE;
        }
        LanguageManager lang = LanguageManager.getInstance();

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(lang.getString("welcome.v2.title"));
        dialog.setHeaderText(null);
        dialog.initOwner(owner);
        dialog.setResizable(false);
        StyleSupport.applyDialogStyles(dialog, owner.getScene());

        VBox content = new VBox(18);
        content.getStyleClass().add("welcome-content");
        content.setPadding(new Insets(26, 30, 22, 30));
        content.setPrefWidth(580);

        Label overline = new Label(mode == Mode.FIRST_RUN ? lang.getString("welcome.mode.first")
                : mode == Mode.UPDATE ? lang.getString("welcome.mode.update") : lang.getString("welcome.mode.daily"));
        overline.getStyleClass().add("welcome-overline");
        Label title = new Label(mode == Mode.UPDATE
                ? java.text.MessageFormat.format(lang.getString("welcome.update.heading"), util.AppInfo.VERSION)
                : mode == Mode.DAILY ? lang.getString("welcome.mode.daily.heading")
                : lang.getString("welcome.v2.heading"));
        title.getStyleClass().add("welcome-heading");
        title.setWrapText(true);

        VBox monogram = new VBox();
        monogram.getStyleClass().add("welcome-monogram-box");
        monogram.setAlignment(Pos.CENTER);
        Node monogramGraphic;
        try (java.io.InputStream stream = WelcomeDialog.class.getResourceAsStream("/resources/icons/app.png")) {
            if (stream != null) {
                ImageView icon = new ImageView(new Image(stream));
                icon.setFitWidth(34);
                icon.setFitHeight(34);
                icon.setPreserveRatio(true);
                javafx.scene.shape.Rectangle clip = new javafx.scene.shape.Rectangle(34, 34);
                clip.setArcWidth(11);
                clip.setArcHeight(11);
                icon.setClip(clip);
                icon.getStyleClass().add("welcome-monogram-image");
                monogramGraphic = icon;
            } else {
                monogramGraphic = monogramFallback();
            }
        } catch (Exception ignored) {
            monogramGraphic = monogramFallback();
        }
        monogram.getChildren().add(monogramGraphic);

        VBox heroText = new VBox(4);
        Label heroTitle = new Label(lang.getString("welcome.v2.hero.title"));
        heroTitle.getStyleClass().add("welcome-hero-title");
        heroTitle.setWrapText(true);
        Label heroBody = new Label(lang.getString("welcome.v2.hero.body"));
        heroBody.getStyleClass().add("welcome-hero-body");
        heroBody.setWrapText(true);
        heroText.getChildren().addAll(heroTitle, heroBody);
        HBox.setHgrow(heroText, Priority.ALWAYS);

        HBox hero = new HBox(12, monogram, heroText);
        hero.setAlignment(Pos.CENTER_LEFT);
        hero.getStyleClass().add("welcome-hero");
        hero.setPadding(new Insets(10, 14, 10, 14));

        CheckBox showOnStartup = new CheckBox(lang.getString("welcome.v2.show.on.startup"));
        showOnStartup.setSelected(true);
        showOnStartup.selectedProperty().addListener((obs, oldVal, newVal) ->
                AppPreferences.setBoolean(AppPreferences.WELCOME_SHOW_ON_STARTUP, newVal));

        Route[] selected = {Route.NONE};
        Button start = new Button(lang.getString("welcome.v2.start"));
        start.getStyleClass().addAll("modern-button", "button-primary", "welcome-start");
        start.setDefaultButton(true);
        start.setOnAction(e -> dialog.close());

        Label tagline = new Label(mode == Mode.UPDATE ? lang.getString("welcome.update.tagline")
                : lang.getString("welcome3.tagline"));
        tagline.getStyleClass().add("welcome3-tagline");
        tagline.setWrapText(true);

        // 首启三路径：卡片式入口，说明“现在能得到什么”，详细介绍留给帮助中心
        HBox cards = new HBox(10);
        cards.getStyleClass().add("welcome3-cards");
        cards.setAlignment(Pos.TOP_LEFT);
        for (Route route : new Route[] {Route.CREATE_PLAN, Route.IMPORT_HISTORY, Route.START_RECORDING}) {
            String prefix = switch (route) {
                case CREATE_PLAN -> "create_plan";
                case IMPORT_HISTORY -> "import_history";
                default -> "start_recording";
            };
            Label cardTitle = new Label(lang.getString("welcome3." + prefix + ".title"));
            cardTitle.getStyleClass().add("welcome3-card-title");
            cardTitle.setWrapText(true);
            Label cardBody = new Label(lang.getString("welcome3." + prefix + ".body"));
            cardBody.getStyleClass().add("welcome3-card-body");
            cardBody.setWrapText(true);
            Button option = new Button(lang.getString("welcome3." + prefix + ".action"));
            option.getStyleClass().addAll("modern-button", route == Route.CREATE_PLAN
                    ? "button-primary" : "button-secondary");
            option.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
            option.setOnAction(e -> {
                selected[0] = route;
                dialog.close();
            });
            Region cardSpacer = new Region();
            VBox.setVgrow(cardSpacer, Priority.ALWAYS);
            VBox card = new VBox(6, cardTitle, cardBody, cardSpacer, option);
            card.getStyleClass().add("welcome3-card");
            card.setMinHeight(158);
            if (route == Route.CREATE_PLAN) {
                card.getStyleClass().add("welcome3-card-primary");
            }
            HBox.setHgrow(card, Priority.ALWAYS);
            card.setMaxWidth(Double.MAX_VALUE);
            cards.getChildren().add(card);
        }

        Label versionText = new Label(java.text.MessageFormat.format(lang.getString("welcome3.version"), util.AppInfo.VERSION));
        versionText.getStyleClass().add("welcome3-version");
        Button help = new Button(lang.getString("welcome3.help"));
        help.getStyleClass().addAll("modern-button", "button-quiet", "modern-button-xs");
        help.setOnAction(e -> {
            Dialog<Void> helpDialog = new Dialog<>();
            helpDialog.setTitle(lang.getString("welcome3.help"));
            StyleSupport.applyDialogStyles(helpDialog, owner.getScene());
            javafx.scene.control.ScrollPane scroll = new javafx.scene.control.ScrollPane(
                    ui.content.ContentRenderer.render(ui.content.MarkdownContentParser.parse(
                            util.LanguageManager.getInstance().getString("guide.content"), null)));
            scroll.setFitToWidth(true);
            scroll.setPrefSize(720, 520);
            helpDialog.getDialogPane().setContent(scroll);
            helpDialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
            helpDialog.showAndWait();
        });

        Region footerSpacer2 = new Region();
        HBox.setHgrow(footerSpacer2, Priority.ALWAYS);
        HBox footer2 = new HBox(10, showOnStartup, versionText, help, footerSpacer2, start);
        footer2.setAlignment(Pos.CENTER_LEFT);
        footer2.getStyleClass().add("welcome3-footer");

        VBox brandText = new VBox(3, overline, title);
        HBox brand = new HBox(12, monogram, brandText);
        brand.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(brandText, Priority.ALWAYS);

        VBox updateNotes = new VBox(6);
        updateNotes.getStyleClass().add("welcome-update-notes");
        for (String line : lang.getString("welcome.update.notes").split("\\n")) {
            if (!line.isBlank()) {
                Label item = new Label("· " + line.strip());
                item.setWrapText(true);
                item.getStyleClass().add("welcome3-card-body");
                updateNotes.getChildren().add(item);
            }
        }

        if (mode == Mode.UPDATE) {
            start.setText(lang.getString("welcome.update.close"));
            showOnStartup.setVisible(false);
            showOnStartup.setManaged(false);
            content.getChildren().addAll(brand, tagline, updateNotes, footer2);
        } else {
            content.getChildren().addAll(brand, tagline, cards, footer2);
        }

        // Dialog 需要一个 ButtonType 才能正常 close；按钮栏在 CSS 中隐藏，
        // 真正的「开始使用 / 关闭」放在内容底部，避免裁切和焦点异常。
        dialog.getDialogPane().getButtonTypes().add(
                new ButtonType(lang.getString("welcome.v2.close"), ButtonType.CANCEL.getButtonData()));
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().setPrefWidth(760);
        dialog.getDialogPane().setMinWidth(680);
        dialog.getDialogPane().getStyleClass().add("welcome-dialog");

        // 高 DPI 下窗口落在半像素位置会整体发虚，显示后对齐到整数像素
        dialog.getDialogPane().sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene != null) {
                javafx.application.Platform.runLater(() -> {
                    javafx.stage.Window window = newScene.getWindow();
                    if (window != null) {
                        window.setX(Math.round(window.getX()));
                        window.setY(Math.round(window.getY()));
                    }
                });
            }
        });
        dialog.showAndWait();
        AppPreferences.setString(AppPreferences.LAST_SEEN_VERSION, util.AppInfo.VERSION);
        return mode == Mode.UPDATE ? Route.NONE : selected[0];
    }

    /** 原生 JavaFX 欢迎文案，避免 WebView 在缩放屏幕上的模糊。 */
    private static javafx.scene.layout.VBox welcomeIntro(String text) {
        javafx.scene.layout.VBox box = new javafx.scene.layout.VBox(8);
        box.setPadding(new Insets(16, 20, 16, 20));
        for (String raw : (text == null ? "" : text).split("\n")) {
            String line = raw == null ? "" : raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            Label label = new Label();
            label.setWrapText(true);
            label.setMaxWidth(Double.MAX_VALUE);
            if (line.startsWith("## ")) {
                label.setText(line.substring(3).trim());
                label.getStyleClass().add("welcome-intro-heading");
            } else {
                label.setText(line.replace("**", ""));
                label.getStyleClass().add("welcome-intro-text");
            }
            box.getChildren().add(label);
        }
        return box;
    }

    private static Label monogramFallback() {
        Label label = new Label("FA");
        label.getStyleClass().add("welcome-monogram");
        return label;
    }

    private static HBox feature(String index, String title, String body) {
        Label number = new Label(index);
        number.getStyleClass().add("welcome-feature-index");
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("welcome-feature-title");
        Label bodyLabel = new Label(body);
        bodyLabel.getStyleClass().add("welcome-feature-desc");
        bodyLabel.setWrapText(true);
        VBox text = new VBox(3, titleLabel, bodyLabel);
        HBox row = new HBox(14, number, text);
        row.setAlignment(Pos.TOP_LEFT);
        HBox.setHgrow(text, Priority.ALWAYS);
        return row;
    }
}
