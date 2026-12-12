package ui;

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import api.ApiDevice;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import util.LanguageManager;
import util.UIStyleManager;

/**
 * 设置对话框（从 MainView 抽出的独立 UI 组件）。
 *
 * <p>包含三个标签页：操作指南、语言、界面风格。
 * 语言/风格切换通过单例管理器即时生效，对话框自身会监听变化刷新文本。
 *
 * <p>使用方式：{@code SettingsDialog.show(ownerScene)}。
 */
public final class SettingsDialog {

    private final Scene ownerScene;
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private ui.content.GuideContentView guideView;

    private SettingsDialog(Scene ownerScene) {
        this.ownerScene = ownerScene;
    }

    /** 打开设置对话框（模态）。 */
    public static void show(Scene ownerScene) {
        new SettingsDialog(ownerScene).showDialog();
    }

    private void showDialog() {
        Dialog<Void> settingsDialog = new Dialog<>();
        StyleSupport.applyDialogStyles(settingsDialog, ownerScene);

        // 创建标签页
        TabPane settingsTabs = new TabPane();
        Tab guideTab = new Tab();
        Tab generalTab = new Tab();
        Tab languageTab = new Tab();
        Tab styleTab = new Tab();
        Tab aiTab = new Tab();
        Tab apiTab = new Tab();

        // 创建视图
        javafx.scene.Node guideContent = createUserGuideView();
        VBox generalView = createGeneralSettingsView();
        VBox languageView = createLanguageSettingsView(settingsDialog, guideTab, languageTab, styleTab);
        VBox styleView = createStyleSettingsView(settingsDialog, guideTab, languageTab, styleTab);
        VBox aiView = createAiSettingsView();
        VBox apiView = createMobileApiView();

        guideTab.setContent(guideContent);
        generalTab.setContent(scrollTab(generalView));
        languageTab.setContent(scrollTab(languageView));
        styleTab.setContent(scrollTab(styleView));
        aiTab.setContent(scrollTab(aiView));
        apiTab.setContent(scrollTab(apiView));
        guideTab.setClosable(false);
        generalTab.setClosable(false);
        languageTab.setClosable(false);
        styleTab.setClosable(false);
        aiTab.setClosable(false);
        apiTab.setClosable(false);

        // 更新标签页标题的函数
        Runnable updateTabTitles = () -> {
            guideTab.setText(languageManager.getString("settings.tab.guide"));
            generalTab.setText(languageManager.getString("settings.tab.general"));
            languageTab.setText(languageManager.getString("settings.tab.language"));
            styleTab.setText(languageManager.getString("settings.tab.style"));
            aiTab.setText(languageManager.getString("settings.tab.ai"));
            apiTab.setText(languageManager.getString("settings.tab.api"));
            settingsDialog.setTitle(languageManager.getString("settings.title"));
            settingsDialog.setHeaderText(languageManager.getString("settings.header"));
        };
        updateTabTitles.run();

        // 监听语言变化，更新对话框和标签页标题
        languageManager.currentLanguageProperty().addListener((obs, oldVal, newVal) -> updateTabTitles.run());

        settingsTabs.getTabs().addAll(guideTab, generalTab, languageTab, styleTab, aiTab, apiTab);
        settingsTabs.getSelectionModel().select(generalTab);
        settingsTabs.getStyleClass().add("settings-tabs");
        settingsTabs.setPrefWidth(820);
        settingsTabs.setPrefHeight(520);
        settingsTabs.setMinWidth(0);

        // 使用 ScrollPane 包装内容，确保可以滚动
        ScrollPane scrollPane = new ScrollPane(settingsTabs);
        scrollPane.getStyleClass().add("settings-scroll");
        scrollPane.setFitToWidth(true);
        scrollPane.setFitToHeight(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);

        settingsDialog.getDialogPane().setContent(scrollPane);
        settingsDialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        // 3.2：去掉 950 最小宽度，让 800×600 窗口也能完整显示
        settingsDialog.getDialogPane().setPrefWidth(880);
        settingsDialog.getDialogPane().setPrefHeight(560);
        settingsDialog.getDialogPane().setMinWidth(640);
        settingsDialog.getDialogPane().setMinHeight(420);

        settingsDialog.showAndWait();
    }

    /** 手机本地 API：默认关闭；启动后显示一次性配对码与设备列表。 */
    private VBox createMobileApiView() {
        VBox box = new VBox(14);
        box.setPadding(new Insets(20));

        Label title = new Label(languageManager.getString("settings.api.title"));
        title.getStyleClass().add("label-dialog-title");
        Label desc = new Label(languageManager.getString("settings.api.desc"));
        desc.setWrapText(true);
        desc.getStyleClass().add("label-14");

        Label status = new Label();
        status.setWrapText(true);
        status.getStyleClass().add("label-info");
        Button toggle = new Button();
        toggle.getStyleClass().addAll("modern-button", "button-primary");

        Label pairing = new Label();
        pairing.setWrapText(true);
        pairing.getStyleClass().add("label-bold-13");
        pairing.setVisible(false);
        Button pair = new Button(languageManager.getString("settings.api.pair"));
        pair.getStyleClass().addAll("modern-button", "button-success");
        pair.setDisable(true);
        Button copy = new Button(languageManager.getString("settings.api.copy"));
        copy.getStyleClass().addAll("modern-button", "button-default");
        copy.setDisable(true);
        ImageView qrView = new ImageView();
        qrView.setFitWidth(180);
        qrView.setPreserveRatio(true);
        qrView.setVisible(false);
        qrView.setManaged(false);

        Label devicesTitle = new Label(languageManager.getString("settings.api.devices"));
        devicesTitle.getStyleClass().add("label-bold-13");
        VBox devices = new VBox(4);
        Button revokeAll = new Button(languageManager.getString("settings.api.revoke.all"));
        revokeAll.getStyleClass().addAll("modern-button", "button-danger");
        revokeAll.setDisable(true);

        Label hint = new Label(languageManager.getString("settings.api.cert.hint"));
        hint.setWrapText(true);
        hint.getStyleClass().add("label-info");

        final Runnable[] refreshRef = new Runnable[1];
        Runnable refresh = () -> {
            boolean running = api.ApiServerManager.running();
            status.setText(languageManager.getString(running
                    ? "settings.api.status.running" : "settings.api.status.stopped")
                    + (running ? "  https://127.0.0.1:" + api.ApiServerManager.port() : ""));
            toggle.setText(languageManager.getString(running
                    ? "settings.api.stop" : "settings.api.start"));
            pair.setDisable(!running);
            revokeAll.setDisable(!running || api.ApiServerManager.devices().isEmpty());
            devices.getChildren().clear();
            if (running) {
                for (ApiDevice device : api.ApiServerManager.devices()) {
                    Label row = new Label((device.revoked() ? "[revoked] " : "") + device.name()
                            + " · " + device.id().substring(0, Math.min(8, device.id().length())));
                    row.getStyleClass().add("label-info");
                    Button revoke = new Button(languageManager.getString("settings.api.revoke"));
                    revoke.getStyleClass().addAll("modern-button", "button-quiet");
                    revoke.setDisable(device.revoked());
                    revoke.setOnAction(event -> {
                        api.ApiServerManager.revoke(device.id());
                        refreshRef[0].run();
                    });
                    devices.getChildren().add(new HBox(8, row, revoke));
                }
                if (devices.getChildren().isEmpty()) {
                    devices.getChildren().add(new Label(languageManager.getString("settings.api.devices.empty")));
                }
            }
        };
        refreshRef[0] = refresh;

        toggle.setOnAction(event -> {
            try {
                if (api.ApiServerManager.running()) {
                    api.ApiServerManager.stop();
                    pairing.setVisible(false);
                    copy.setDisable(true);
                } else {
                    api.ApiServerManager.start(util.StoragePaths.dataDir());
                }
                refresh.run();
            } catch (java.io.IOException | RuntimeException failure) {
                Alert alert = new Alert(Alert.AlertType.ERROR);
                StyleSupport.applyAlertStyles(alert, ownerScene);
                alert.setTitle(languageManager.getString("alert.title.error"));
                alert.setHeaderText(null);
                alert.setContentText(languageManager.getString("settings.api.start.failed")
                        + "\n" + failure.getMessage());
                alert.showAndWait();
            }
        });
        pair.setOnAction(event -> {
            String code = api.ApiServerManager.startPairing();
            if (code == null) {
                return;
            }
            pairing.setText(languageManager.getString("settings.api.pair.code") + "  " + code);
            pairing.setVisible(true);
            copy.setDisable(false);
            try {
                String host = api.ApiServerManager.server().config().bindAddress();
                if (host == null || host.isBlank() || "0.0.0.0".equals(host)) {
                    host = java.net.InetAddress.getLocalHost().getHostAddress();
                }
                String url = "https://" + host + ":" + api.ApiServerManager.port()
                        + "/mobile/?pair=" + code;
                var matrix = new com.google.zxing.qrcode.QRCodeWriter().encode(url,
                        com.google.zxing.BarcodeFormat.QR_CODE, 360, 360,
                        java.util.Map.of(com.google.zxing.EncodeHintType.MARGIN, 1));
                WritableImage image = new WritableImage(matrix.getWidth(), matrix.getHeight());
                var writer = image.getPixelWriter();
                for (int y = 0; y < matrix.getHeight(); y++) {
                    for (int x = 0; x < matrix.getWidth(); x++) {
                        writer.setArgb(x, y, matrix.get(x, y) ? 0xFF1D2A24 : 0xFFFFFFFF);
                    }
                }
                qrView.setImage(image);
                qrView.setVisible(true);
                qrView.setManaged(true);
            } catch (Exception ignored) {
                qrView.setVisible(false);
                qrView.setManaged(false);
            }
        });
        copy.setOnAction(event -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(pairing.getText());
            Clipboard.getSystemClipboard().setContent(content);
        });
        revokeAll.setOnAction(event -> {
            api.ApiServerManager.revokeAll();
            refresh.run();
        });

        refresh.run();
        HBox actions = new HBox(10, toggle, pair, copy);
        actions.setAlignment(Pos.CENTER_LEFT);
        box.getChildren().addAll(title, desc, status, actions, pairing, qrView,
                new Label(languageManager.getString("settings.api.qr.hint")),
                devicesTitle, devices, revokeAll, hint);
        return box;
    }
    /** 创建“AI 分析”设置视图：开关 + 接口地址/Key/模型。 */
    private VBox createAiSettingsView() {
        VBox box = new VBox(14);
        box.setPadding(new Insets(20));

        Label titleLabel = new Label();
        titleLabel.getStyleClass().add("label-dialog-title");

        Label descLabel = new Label();
        descLabel.setWrapText(true);
        descLabel.getStyleClass().add("label-14");

        CheckBox enabledCheck = new CheckBox();
        enabledCheck.setSelected(util.AppPreferences.getBoolean(service.AiAnalysisService.KEY_ENABLED, false));
        ComboBox<String> modeBox = new ComboBox<>();
        modeBox.getItems().addAll("AUTO", "OFFLINE", "ONLINE", "PI");
        modeBox.setValue(util.AppPreferences.getString(agent.AgentRuntimeSelector.PREF_RUNTIME_MODE, "AUTO"));
        modeBox.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(String value) {
                return value == null ? "" : languageManager.getString(
                        "settings.ai.runtime." + value.toLowerCase(java.util.Locale.ROOT));
            }
            @Override public String fromString(String text) { return null; }
        });
        CheckBox autoPaidCheck = new CheckBox();
        autoPaidCheck.setSelected(util.AppPreferences.getBoolean(
                agent.AgentRuntimeSelector.PREF_AUTO_ALLOW_PAID, false));

        TextField endpointField = new TextField(util.AppPreferences.getString(service.AiAnalysisService.KEY_ENDPOINT, ""));
        endpointField.setPromptText("https://api.openai.com/v1/chat/completions");
        PasswordField apiKeyField = new PasswordField();
        apiKeyField.setText(service.AiAnalysisService.loadApiKey());
        TextField apiKeyVisible = new TextField();
        apiKeyVisible.textProperty().bindBidirectional(apiKeyField.textProperty());
        apiKeyVisible.setVisible(false);
        apiKeyVisible.setManaged(false);
        Button apiKeyVisibility = new Button();
        apiKeyVisibility.getStyleClass().addAll("modern-button", "button-default");
        apiKeyVisibility.setFocusTraversable(false);
        apiKeyVisibility.setOnAction(e -> {
            boolean show = !apiKeyVisible.isVisible();
            apiKeyVisible.setVisible(show);
            apiKeyVisible.setManaged(show);
            apiKeyVisibility.setText(languageManager.getString(
                    show ? "settings.ai.hide.key" : "settings.ai.show.key"));
            if (show) {
                apiKeyVisible.requestFocus();
            }
        });
        TextField modelField = new TextField(util.AppPreferences.getString(service.AiAnalysisService.KEY_MODEL, ""));
        modelField.setPromptText("gpt-4o-mini");

        Label endpointLabel = new Label();
        Label apiKeyLabel = new Label();
        Label modelLabel = new Label();
        Label runtimeLabel = new Label();
        Label hintLabel = new Label();
        hintLabel.setWrapText(true);
        hintLabel.getStyleClass().add("label-info");
        Label savedLabel = new Label();
        savedLabel.getStyleClass().add("label-success-small");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.add(endpointLabel, 0, 0);
        grid.add(endpointField, 1, 0);
        grid.add(apiKeyLabel, 0, 1);
        javafx.scene.layout.StackPane keyStack = new javafx.scene.layout.StackPane(apiKeyField, apiKeyVisible);
        keyStack.setPrefWidth(javafx.scene.layout.Region.USE_COMPUTED_SIZE);
        keyStack.setMaxWidth(520);
        HBox keyBox = new HBox(8, keyStack, apiKeyVisibility);
        keyBox.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(keyStack, javafx.scene.layout.Priority.ALWAYS);
        grid.add(keyBox, 1, 1);
        grid.add(modelLabel, 0, 2);
        grid.add(modelField, 1, 2);
        grid.add(runtimeLabel, 0, 3);
        grid.add(modeBox, 1, 3);
        grid.add(autoPaidCheck, 1, 4);
        endpointField.setPrefWidth(360);
        apiKeyField.setPrefWidth(360);
        modelField.setPrefWidth(200);

        Button saveBtn = new Button();
        saveBtn.getStyleClass().addAll("modern-button", "button-primary");
        saveBtn.setOnAction(e -> {
            util.AppPreferences.setBoolean(service.AiAnalysisService.KEY_ENABLED, enabledCheck.isSelected());
            util.AppPreferences.setString(service.AiAnalysisService.KEY_ENDPOINT, endpointField.getText());
            util.CredentialStore.save(apiKeyField.getText());
            util.AppPreferences.remove(service.AiAnalysisService.KEY_API_KEY);
            util.AppPreferences.setString(service.AiAnalysisService.KEY_MODEL, modelField.getText());
            util.AppPreferences.setString(agent.AgentRuntimeSelector.PREF_RUNTIME_MODE,
                    modeBox.getValue() == null ? "AUTO" : modeBox.getValue());
            util.AppPreferences.setBoolean(agent.AgentRuntimeSelector.PREF_AUTO_ALLOW_PAID,
                    autoPaidCheck.isSelected());
            savedLabel.setText(languageManager.getString("settings.ai.saved"));
        });

        Runnable updateTexts = () -> {
            titleLabel.setText(languageManager.getString("settings.ai.title"));
            descLabel.setText(languageManager.getString("settings.ai.description"));
            enabledCheck.setText(languageManager.getString("settings.ai.enabled"));
            endpointLabel.setText(languageManager.getString("settings.ai.endpoint"));
            apiKeyLabel.setText(languageManager.getString("settings.ai.apiKey"));
            apiKeyVisibility.setText(languageManager.getString(
                    apiKeyVisible.isVisible() ? "settings.ai.hide.key" : "settings.ai.show.key"));
            modelLabel.setText(languageManager.getString("settings.ai.model"));
            runtimeLabel.setText(languageManager.getString("settings.ai.runtimeMode"));
            autoPaidCheck.setText(languageManager.getString("settings.ai.autoPaid"));
            hintLabel.setText(languageManager.getString("settings.ai.hint"));
            saveBtn.setText(languageManager.getString("settings.ai.save"));
        };
        updateTexts.run();
        languageManager.currentLanguageProperty().addListener((obs, oldVal, newVal) -> updateTexts.run());

        box.getChildren().addAll(titleLabel, descLabel, enabledCheck, grid, hintLabel, saveBtn, savedLabel);
        return box;
    }

    /** 创建“通用”设置视图（启动选项等）。 */
    private VBox createGeneralSettingsView() {
        VBox box = new VBox(15);
        box.setPadding(new Insets(20));

        Label titleLabel = new Label();
        titleLabel.getStyleClass().add("label-dialog-title");

        Label descLabel = new Label();
        descLabel.setWrapText(true);

        CheckBox showWelcomeCheck = new CheckBox();
        showWelcomeCheck.setSelected(util.AppPreferences.getBoolean(
                util.AppPreferences.WELCOME_SHOW_ON_STARTUP, true));
        showWelcomeCheck.selectedProperty().addListener((obs, oldVal, newVal) ->
                util.AppPreferences.setBoolean(util.AppPreferences.WELCOME_SHOW_ON_STARTUP, newVal));

        Label hintLabel = new Label();
        hintLabel.getStyleClass().add("label-info");
        hintLabel.setWrapText(true);

        Label versionLabel = new Label();
        versionLabel.getStyleClass().add("label-info");

        CheckBox reminderCheck = new CheckBox();
        reminderCheck.setSelected(util.AppPreferences.getBoolean(
                service.TrainingReminderService.KEY_ENABLED, true));
        CheckBox reduceMotionCheck = new CheckBox();
        reduceMotionCheck.setSelected(ui.motion.Motion.reduced());
        reduceMotionCheck.selectedProperty().addListener((obs, oldVal, newVal) ->
                ui.motion.Motion.setReducedMotion(newVal));
        reminderCheck.selectedProperty().addListener((obs, oldVal, newVal) ->
                util.AppPreferences.setBoolean(service.TrainingReminderService.KEY_ENABLED, newVal));

        Label closeLabel = new Label();
        ComboBox<String> closeCombo = new ComboBox<>(FXCollections.observableArrayList(
                languageManager.getString("settings.close.tray"),
                languageManager.getString("settings.close.exit")));
        closeCombo.getSelectionModel().select(service.TrayService.minimizeToTrayOnClose() ? 0 : 1);
        closeCombo.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                boolean tray = closeCombo.getSelectionModel().getSelectedIndex() == 0;
                util.AppPreferences.setString(service.TrayService.KEY_CLOSE_ACTION, tray ? "TRAY" : "EXIT");
            }
        });
        HBox closeRow = new HBox(10, closeLabel, closeCombo);
        closeRow.setAlignment(Pos.CENTER_LEFT);
        Label closeHint = new Label();
        closeHint.getStyleClass().add("label-info");
        closeHint.setWrapText(true);

        // 界面缩放（无障碍）
        HBox scaleRow = new HBox(10);
        scaleRow.setAlignment(Pos.CENTER_LEFT);
        Label scaleLabel = new Label();
        ComboBox<Integer> scaleCombo = new ComboBox<>(FXCollections.observableArrayList(100, 110, 125, 150));
        scaleCombo.getSelectionModel().select(Integer.valueOf(util.UiScale.currentScale()));
        scaleCombo.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                util.AppPreferences.setInt(util.UiScale.KEY, newVal);
                util.UiScale.applyWithScale(ownerScene, newVal);
            }
        });
        scaleRow.getChildren().addAll(scaleLabel, scaleCombo);

        // 本地版本检查
        Label versionRowLabel = new Label();
        Button checkUpdateBtn = new Button();
        checkUpdateBtn.getStyleClass().addAll("modern-button", "button-default");
        checkUpdateBtn.setOnAction(e -> {
            service.UpdateCheckService.UpdateInfo info = service.UpdateCheckService.checkLocalUpdate();
            Alert alert = new Alert(info.available() ? Alert.AlertType.INFORMATION : Alert.AlertType.INFORMATION);
            StyleSupport.applyAlertStyles(alert, ownerScene);
            alert.setTitle(languageManager.getString("settings.update.title"));
            if (info.available()) {
                alert.setHeaderText(String.format(languageManager.getString("settings.update.available"),
                        info.latestVersion()));
                alert.setContentText(info.notes().isBlank()
                        ? languageManager.getString("settings.update.notes.empty") : info.notes());
            } else {
                alert.setHeaderText(String.format(languageManager.getString("settings.update.latest"),
                        util.AppInfo.VERSION));
                alert.setContentText(languageManager.getString("settings.update.hint"));
            }
            alert.showAndWait();
        });
        HBox versionRow = new HBox(10, versionRowLabel, checkUpdateBtn);
        versionRow.setAlignment(Pos.CENTER_LEFT);

        // 单位设置
        Label unitTitle = new Label();
        unitTitle.getStyleClass().add("label-bold-13");
        Label weightUnitLabel = new Label();
        ComboBox<String> weightUnitCombo = new ComboBox<>();
        weightUnitCombo.setItems(FXCollections.observableArrayList("kg", "lb"));
        weightUnitCombo.getSelectionModel().select(util.Units.pounds() ? "lb" : "kg");
        weightUnitCombo.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                util.AppPreferences.setString(util.Units.KEY_WEIGHT, newVal.equals("lb") ? "LB" : "KG");
            }
        });
        Label lengthUnitLabel = new Label();
        ComboBox<String> lengthUnitCombo = new ComboBox<>();
        lengthUnitCombo.setItems(FXCollections.observableArrayList("cm", "in"));
        lengthUnitCombo.getSelectionModel().select(util.Units.inches() ? "in" : "cm");
        lengthUnitCombo.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                util.AppPreferences.setString(util.Units.KEY_LENGTH, newVal.equals("in") ? "IN" : "CM");
            }
        });
        HBox unitRow = new HBox(10, weightUnitLabel, weightUnitCombo, lengthUnitLabel, lengthUnitCombo);
        unitRow.setAlignment(Pos.CENTER_LEFT);

        Label assumptionTitle = new Label();
        assumptionTitle.getStyleClass().add("label-bold-13");
        Label assumptionBody = new Label();
        assumptionBody.setWrapText(true);
        assumptionBody.setMaxWidth(520);
        assumptionBody.getStyleClass().add("label-info");

        Runnable updateTexts = () -> {
            titleLabel.setText(languageManager.getString("settings.general.title"));
            descLabel.setText(languageManager.getString("settings.general.description"));
            showWelcomeCheck.setText(languageManager.getString("welcome.show.on.startup"));
            hintLabel.setText(languageManager.getString("welcome.show.on.startup.hint"));
            unitTitle.setText(languageManager.getString("settings.units.title"));
            versionLabel.setText(String.format(languageManager.getString("settings.version.line"),
                    util.AppInfo.VERSION));
            scaleLabel.setText(languageManager.getString("settings.ui.scale"));
            versionRowLabel.setText(languageManager.getString("settings.update.check"));
            checkUpdateBtn.setText(languageManager.getString("settings.update.button"));
            reminderCheck.setText(String.format(languageManager.getString("settings.reminder.enabled"),
                    service.TrainingReminderService.DEFAULT_INTERVAL_DAYS));
            reduceMotionCheck.setText(languageManager.getString("settings.motion.reduce"));
            closeLabel.setText(languageManager.getString("settings.close.label"));
            closeHint.setText(languageManager.getString("settings.close.hint"));
            int closeIndex = closeCombo.getSelectionModel().getSelectedIndex();
            closeCombo.setItems(FXCollections.observableArrayList(
                    languageManager.getString("settings.close.tray"),
                    languageManager.getString("settings.close.exit")));
            closeCombo.getSelectionModel().select(Math.max(0, closeIndex));
            weightUnitLabel.setText(languageManager.getString("settings.units.weight"));
            lengthUnitLabel.setText(languageManager.getString("settings.units.length"));
            assumptionTitle.setText(languageManager.getString("settings.assumptions.title"));
            assumptionBody.setText(languageManager.getString("settings.assumptions.body"));
        };
        updateTexts.run();
        languageManager.currentLanguageProperty().addListener((obs, oldVal, newVal) -> updateTexts.run());

        box.getChildren().addAll(titleLabel, descLabel, showWelcomeCheck, hintLabel, reminderCheck,
                reduceMotionCheck, closeRow, closeHint, unitTitle, unitRow, assumptionTitle, assumptionBody,
                scaleRow, versionRow, versionLabel);
        return box;
    }

    /**
     * 创建操作指南视图。
     */
    /** 每个设置页单独滚动，避免内容超出 Tab 高度后无法查看。 */
    private static ScrollPane scrollTab(javafx.scene.Node content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.getStyleClass().add("settings-scroll");
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        return scroll;
    }

    private javafx.scene.Node createUserGuideView() {
        guideView = new ui.content.GuideContentView();
        return guideView.create();
    }

    /**
     * 创建 UI 风格设置视图。
     */
    /** 主题选项：单选 + 两色预览，避免四套主题只剩文字差异。 */
    private HBox styleOption(RadioButton button, String background, String accent) {
        javafx.scene.layout.Region swatch = new javafx.scene.layout.Region();
        swatch.getStyleClass().add("theme-swatch");
        swatch.setStyle("-fx-background-color: " + background + ";");
        javafx.scene.layout.Region accentDot = new javafx.scene.layout.Region();
        accentDot.getStyleClass().add("theme-swatch-accent");
        accentDot.setStyle("-fx-background-color: " + accent + ";");
        HBox swatchBox = new HBox(0, swatch, accentDot);
        swatchBox.getStyleClass().add("theme-swatch-box");
        button.setGraphic(swatchBox);
        button.setGraphicTextGap(12);
        HBox row = new HBox(button);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private VBox createStyleSettingsView(Dialog<Void> settingsDialog, Tab guideTab,
                                         Tab languageTab, Tab styleTab) {
        VBox styleBox = new VBox(20);
        styleBox.setPadding(new Insets(20));
        styleBox.setMinWidth(0);

        Label titleLabel = new Label();
        titleLabel.getStyleClass().add("label-title");

        Label descLabel = new Label();
        descLabel.getStyleClass().add("label-subtitle");
        descLabel.setWrapText(true);

        ToggleGroup styleGroup = new ToggleGroup();
        UIStyleManager styleManager = UIStyleManager.getInstance();

        RadioButton coolToneBtn = new RadioButton();
        coolToneBtn.setToggleGroup(styleGroup);
        coolToneBtn.setSelected(styleManager.getCurrentStyle() == UIStyleManager.UIStyle.COOL_TONE);
        coolToneBtn.getStyleClass().add("settings-choice-button");

        RadioButton warmToneBtn = new RadioButton();
        warmToneBtn.setToggleGroup(styleGroup);
        warmToneBtn.setSelected(styleManager.getCurrentStyle() == UIStyleManager.UIStyle.WARM_TONE);
        warmToneBtn.getStyleClass().add("settings-choice-button");

        RadioButton dayModeBtn = new RadioButton();
        dayModeBtn.setToggleGroup(styleGroup);
        dayModeBtn.setSelected(styleManager.getCurrentStyle() == UIStyleManager.UIStyle.DAY_MODE);
        dayModeBtn.getStyleClass().add("settings-choice-button");

        RadioButton nightModeBtn = new RadioButton();
        nightModeBtn.setToggleGroup(styleGroup);
        nightModeBtn.setSelected(styleManager.getCurrentStyle() == UIStyleManager.UIStyle.NIGHT_MODE);
        nightModeBtn.getStyleClass().add("settings-choice-button");

        VBox radioBox = new VBox(10);
        radioBox.getChildren().addAll(
                styleOption(coolToneBtn, "#223247", "#9ac5ff"),
                styleOption(warmToneBtn, "#33271e", "#f7c183"),
                styleOption(dayModeBtn, "#f1ede6", "#326b55"),
                styleOption(nightModeBtn, "#12161b", "#7bdcb5"));
        radioBox.setPadding(new Insets(10));

        coolToneBtn.setMinWidth(150);
        warmToneBtn.setMinWidth(150);
        dayModeBtn.setMinWidth(150);
        nightModeBtn.setMinWidth(150);

        Label infoLabel = new Label();
        infoLabel.getStyleClass().add("label-info");
        infoLabel.setWrapText(true);

        Runnable updateTexts = () -> {
            titleLabel.setText(languageManager.getString("style.title"));
            descLabel.setText(languageManager.getString("style.description"));
            coolToneBtn.setText(languageManager.getString("ui.style.cool.tone"));
            warmToneBtn.setText(languageManager.getString("ui.style.warm.tone"));
            dayModeBtn.setText(languageManager.getString("ui.style.day.mode"));
            nightModeBtn.setText(languageManager.getString("ui.style.night.mode"));
            infoLabel.setText(languageManager.getString("style.info"));
        };
        updateTexts.run();

        Button saveBtn = new Button();
        saveBtn.getStyleClass().addAll("modern-button", "button-success");
        saveBtn.setPrefWidth(140);
        saveBtn.setMinWidth(150);
        saveBtn.setOnAction(e -> {
            RadioButton selected = (RadioButton) styleGroup.getSelectedToggle();
            UIStyleManager.UIStyle newStyle = null;
            if (selected == coolToneBtn) {
                newStyle = UIStyleManager.UIStyle.COOL_TONE;
            } else if (selected == warmToneBtn) {
                newStyle = UIStyleManager.UIStyle.WARM_TONE;
            } else if (selected == dayModeBtn) {
                newStyle = UIStyleManager.UIStyle.DAY_MODE;
            } else if (selected == nightModeBtn) {
                newStyle = UIStyleManager.UIStyle.NIGHT_MODE;
            }
            if (newStyle != null && newStyle != styleManager.getCurrentStyle()) {
                styleManager.setCurrentStyle(newStyle);
                if (settingsDialog != null && settingsDialog.getDialogPane() != null) {
                    settingsDialog.getDialogPane().getStylesheets().clear();
                    StyleSupport.applyDialogStyles(settingsDialog, ownerScene);
                }
                showInfo("style.switch.success");
            }
        });

        Runnable updateSaveBtn = () -> saveBtn.setText(languageManager.getString("style.save"));
        updateSaveBtn.run();

        languageManager.currentLanguageProperty().addListener((obs, oldVal, newVal) -> {
            updateTexts.run();
            updateSaveBtn.run();
            if (settingsDialog != null) {
                settingsDialog.setTitle(languageManager.getString("settings.title"));
                settingsDialog.setHeaderText(languageManager.getString("settings.header"));
            }
            if (guideTab != null) {
                guideTab.setText(languageManager.getString("settings.tab.guide"));
            }
            if (languageTab != null) {
                languageTab.setText(languageManager.getString("settings.tab.language"));
            }
            if (styleTab != null) {
                styleTab.setText(languageManager.getString("settings.tab.style"));
            }
        });

        styleManager.currentStyleProperty().addListener((obs, oldVal, newVal) -> {
            coolToneBtn.setSelected(newVal == UIStyleManager.UIStyle.COOL_TONE);
            warmToneBtn.setSelected(newVal == UIStyleManager.UIStyle.WARM_TONE);
            dayModeBtn.setSelected(newVal == UIStyleManager.UIStyle.DAY_MODE);
            nightModeBtn.setSelected(newVal == UIStyleManager.UIStyle.NIGHT_MODE);
        });

        HBox buttonBox = new HBox();
        buttonBox.setAlignment(Pos.CENTER_LEFT);
        buttonBox.setPadding(new Insets(10, 0, 0, 0));
        buttonBox.getChildren().add(saveBtn);

        styleBox.getChildren().addAll(titleLabel, descLabel, radioBox, infoLabel, buttonBox);
        return styleBox;
    }

    /**
     * 创建语言设置视图。
     */
    private VBox createLanguageSettingsView(Dialog<Void> settingsDialog, Tab guideTab,
                                            Tab languageTab, Tab styleTab) {
        VBox languageBox = new VBox(20);
        languageBox.setPadding(new Insets(20));

        Label titleLabel = new Label(languageManager.getString("language.title"));
        titleLabel.getStyleClass().add("label-dialog-title");

        Label descLabel = new Label(languageManager.getString("language.description"));
        descLabel.getStyleClass().add("label-14");

        ToggleGroup languageGroup = new ToggleGroup();
        RadioButton chineseBtn = new RadioButton(LanguageManager.Language.CHINESE.getDisplayName());
        chineseBtn.setToggleGroup(languageGroup);
        chineseBtn.setSelected(languageManager.getCurrentLanguage() == LanguageManager.Language.CHINESE);
        chineseBtn.getStyleClass().add("settings-choice-button");

        RadioButton englishBtn = new RadioButton(LanguageManager.Language.ENGLISH.getDisplayName());
        englishBtn.setToggleGroup(languageGroup);
        englishBtn.setSelected(languageManager.getCurrentLanguage() == LanguageManager.Language.ENGLISH);
        englishBtn.getStyleClass().add("settings-choice-button");

        VBox radioBox = new VBox(10);
        radioBox.getChildren().addAll(chineseBtn, englishBtn);
        radioBox.setPadding(new Insets(10));

        Label infoLabel = new Label();
        infoLabel.getStyleClass().add("label-info");
        infoLabel.setWrapText(true);
        infoLabel.setText(languageManager.getString("language.info"));

        Button saveBtn = new Button(languageManager.getString("language.save"));
        saveBtn.getStyleClass().addAll("modern-button", "button-success");
        saveBtn.setPrefWidth(140);
        saveBtn.setMinWidth(150);
        saveBtn.setOnAction(e -> {
            RadioButton selected = (RadioButton) languageGroup.getSelectedToggle();
            LanguageManager.Language newLanguage = null;
            if (selected == chineseBtn) {
                newLanguage = LanguageManager.Language.CHINESE;
            } else if (selected == englishBtn) {
                newLanguage = LanguageManager.Language.ENGLISH;
            }
            if (newLanguage != null && newLanguage != languageManager.getCurrentLanguage()) {
                languageManager.setCurrentLanguage(newLanguage);
                titleLabel.setText(languageManager.getString("language.title"));
                descLabel.setText(languageManager.getString("language.description"));
                infoLabel.setText(languageManager.getString("language.info"));
                saveBtn.setText(languageManager.getString("language.save"));
                String switchMessageKey = languageManager.getCurrentLanguage() == LanguageManager.Language.CHINESE
                        ? "language.switch.success.chinese"
                        : "language.switch.success.english";
                showInfo(switchMessageKey);
            }
        });

        languageManager.currentLanguageProperty().addListener((obs, oldVal, newVal) -> {
            titleLabel.setText(languageManager.getString("language.title"));
            descLabel.setText(languageManager.getString("language.description"));
            infoLabel.setText(languageManager.getString("language.info"));
            saveBtn.setText(languageManager.getString("language.save"));
            chineseBtn.setSelected(newVal == LanguageManager.Language.CHINESE);
            englishBtn.setSelected(newVal == LanguageManager.Language.ENGLISH);
            if (settingsDialog != null) {
                settingsDialog.setTitle(languageManager.getString("settings.title"));
                settingsDialog.setHeaderText(languageManager.getString("settings.header"));
            }
            if (guideTab != null) {
                guideTab.setText(languageManager.getString("settings.tab.guide"));
            }
            if (languageTab != null) {
                languageTab.setText(languageManager.getString("settings.tab.language"));
            }
            if (styleTab != null) {
                styleTab.setText(languageManager.getString("settings.tab.style"));
            }
        });

        languageBox.getChildren().addAll(titleLabel, descLabel, radioBox, infoLabel, saveBtn);
        return languageBox;
    }

    private void showInfo(String messageKey) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(languageManager.getString("alert.title.info"));
        alert.setHeaderText(null);
        alert.setContentText(languageManager.getString(messageKey));
        StyleSupport.applyAlertStyles(alert, ownerScene);
        alert.showAndWait();
    }
}
