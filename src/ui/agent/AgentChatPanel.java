package ui.agent;

import agent.AgentEvent;
import agent.AgentGateway;
import agent.AgentPreviewPolicy;
import agent.AgentRequest;
import agent.ContextBuilder;
import agent.MemoryService;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.chart.BarChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import service.AiAgentParser;
import ui.AiAgentHandler;
import service.AgentConversationStore;
import service.AiChatStore;
import storage.Database;
import ui.StyleSupport;
import util.LanguageManager;
import util.SimpleJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * M4「AI 分析教练」合并面板：采用 AI 分析页的对话布局（历史会话/气泡/输入卡），
 * 内核使用 AgentGateway（事件流、停止/重试、提案确认、记忆、外发预览）。
 *
 * <p>AI 不能自行确认提案；采纳/拒绝只走网关用户侧方法（内部 ProposalService 单事务）。
 * 旧 AiChatPanel 不再作为独立页签展示，其文案与视觉 token 由本面板复用。</p>
 */
public final class AgentChatPanel {

    private final TrainingPlan plan;
    private final Supplier<Scene> ownerScene;
    private final Runnable onDataChanged;
    private final Runnable onOpenSettings;
    private final AiAgentHandler agentHandler;
    private LegacyChangeSet lastChangeSet;
    private final LanguageManager language = LanguageManager.getInstance();
    private final AgentGateway gateway = AgentGateway.createForApplication(
            util.StoragePaths.dataDir());
    private final MemoryService memoryService = new MemoryService();
    private final BorderPane root = new BorderPane();
    private final VBox historyList = new VBox(2);
    private final VBox messagesBox = new VBox(10);
    private final Map<String, java.util.ArrayDeque<ToolStep>> toolStepQueues = new java.util.HashMap<>();
    private final java.util.List<String> completedToolNames = new java.util.ArrayList<>();
    private final VBox welcomeBox = new VBox(8);
    private final TextArea input = new TextArea();
    private final Button sendButton = new Button("↑");
    private final Button imageButton = new Button();
    private final HBox attachmentRow = new HBox(8);
    private final Label attachmentLabel = new Label();
    private java.io.File pendingImage;
    private final Button stopButton = new Button();
    private final Button retryButton = new Button();
    private final Button memoryButton = new Button();
    private final Button settingsButton = new Button();
    private final Button newChatButton = new Button();
    private final Button importButton = new Button();
    private final java.util.Set<String> importedLegacyIds = new java.util.HashSet<>();
    private final CheckBox preview = new CheckBox();
    private final Label runtimeLabel = new Label();
    private final Label statusLabel = new Label();
    private final Label historyTitle = new Label();
    private final Label welcomeTitle = new Label();
    private final Label welcomeSub = new Label();
    private ScrollPane messagesScroll;
    private VBox currentAnswer;
    private String currentSessionId;
    private AgentRequest lastRequest;
    private Conversation current;
    private final List<Conversation> conversations = new ArrayList<>();
    private int conversationSeq;

    private static final class Message {
        final boolean user;
        final StringBuilder text;
        Message(boolean user, String text) {
            this.user = user;
            this.text = new StringBuilder(text == null ? "" : text);
        }
    }

    private static final class Conversation {
        final String localId;
        String sessionId;
        String title;
        String persistedId;
        boolean legacy;
        final List<Message> messages = new ArrayList<>();
        Conversation(String localId) {
            this.localId = localId;
        }
    }

    public AgentChatPanel(TrainingPlan plan, Supplier<Scene> ownerScene, Runnable onDataChanged) {
        this(plan, ownerScene, onDataChanged, null, null);
    }

    public AgentChatPanel(TrainingPlan plan, Supplier<Scene> ownerScene, Runnable onDataChanged,
                          Runnable onOpenSettings) {
        this(plan, ownerScene, onDataChanged, onOpenSettings, null);
    }

    public AgentChatPanel(TrainingPlan plan, Supplier<Scene> ownerScene, Runnable onDataChanged,
                          Runnable onOpenSettings, AiAgentHandler agentHandler) {
        this.plan = plan;
        this.ownerScene = ownerScene;
        this.onDataChanged = onDataChanged;
        this.onOpenSettings = onOpenSettings;
        this.agentHandler = agentHandler;
        build();
        gateway.addListener(event -> Platform.runLater(() -> onEvent(event)));
        newConversation();
        loadPersistedConversations();
        importLegacyConversations();
    }

    public Node createView() {
        return root;
    }

    /**
     * 终止 Agent 会话与后台运行时（Pi 侧车等）。安全切换工作区/退出前必须调用，
     * 避免旧工作区的 Agent 进程继续持有文件或向新工作区上下文写入。
     */
    public void dispose() {
        try {
            if (currentSessionId != null) {
                gateway.cancel(currentSessionId);
                currentSessionId = null;
            }
        } catch (RuntimeException ignored) {
            // 取消失败也要继续关闭运行时
        }
        try {
            gateway.close();
        } catch (RuntimeException ignored) {
            // 关闭失败不阻断工作区切换；下次进程启动会重新创建
        }
    }

    public void updateTexts() {
        newChatButton.setText(t("ai.chat.new"));
        importButton.setText(t("agent.history.import"));
        historyTitle.setText(t("ai.chat.history"));
        stopButton.setText(t("agent.stop"));
        retryButton.setText(t("agent.retry"));
        memoryButton.setText(t("agent.memory"));
        settingsButton.setText(t("agent.settings"));
        preview.setText(t("agent.preview"));
        input.setPromptText(t("ai.chat.placeholder"));
        welcomeTitle.setText(t("ai.coach.title"));
        welcomeSub.setText(t("ai.coach.sub"));
        refreshRuntimeLabel();
        statusLabel.setText(readyText());
    }

    /** 顶部同时显示“实际运行”和“配置模式”，AUTO 不再被误报为在线。 */
    private void refreshRuntimeLabel() {
        AgentGateway.RuntimeStatus status = gateway.runtimeStatus();
        String actual = humanRuntime(status.actualName(), status.online());
        String configured = t("agent.mode.configured." + status.configuredMode());
        if (configured.startsWith("agent.mode.configured.")) {
            configured = status.configuredMode();
        }
        runtimeLabel.setText(java.text.MessageFormat.format(
                t("agent.mode.summary"), actual, configured));
        String tooltip = java.text.MessageFormat.format(t("agent.mode.tooltip"),
                status.actualName()) + "\n" + t("agent.mode.configured") + ": " + configured;
        if (status.reason() != null && !status.reason().isBlank()) {
            tooltip += "\n" + t("agent.mode.reason") + ": " + status.reason();
        }
        runtimeLabel.setTooltip(new javafx.scene.control.Tooltip(tooltip));
    }

    private String humanRuntime(String name, boolean online) {
        if (online) {
            return t("agent.mode.online");
        }
        if (name != null && name.toUpperCase(java.util.Locale.ROOT).contains("OFFLINE")) {
            return t("agent.mode.offline");
        }
        if (name != null && name.toUpperCase(java.util.Locale.ROOT).contains("PI")) {
            return t("agent.mode.pi");
        }
        return name == null ? t("agent.mode.offline") : name;
    }

    private boolean onlineModel() {
        return gateway.runtimeStatus().online();
    }

    private String readyText() {
        return t(onlineModel() ? "agent.status.ready.online" : "agent.status.ready");
    }

    /** 「停止」只在生成中出现，「重试」只在出错或取消后出现；空闲时两个都不占位。 */
    private void setRunControls(boolean running, boolean retryable) {
        stopButton.setVisible(running);
        stopButton.setManaged(running);
        retryButton.setVisible(retryable);
        retryButton.setManaged(retryable);
    }

    private void build() {
        root.getStyleClass().add("ai-chat-root");
        root.setMinHeight(0);

        VBox historyPane = new VBox(8);
        historyPane.getStyleClass().add("ai-history-pane");
        historyPane.setPrefWidth(220);
        historyPane.setMinWidth(190);
        newChatButton.getStyleClass().add("ai-new-chat");
        newChatButton.setMaxWidth(Double.MAX_VALUE);
        newChatButton.setOnAction(event -> newConversation());
        historyTitle.getStyleClass().add("ai-history-title");
        ScrollPane historyScroll = new ScrollPane(historyList);
        historyScroll.setFitToWidth(true);
        historyScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        historyScroll.getStyleClass().add("ai-history-scroll");
        VBox.setVgrow(historyScroll, Priority.ALWAYS);
        importButton.getStyleClass().addAll("modern-button", "button-quiet");
        importButton.setMaxWidth(Double.MAX_VALUE);
        importButton.setOnAction(event -> importLegacyConversations());
        historyList.setId("agent-history");
        historyPane.getChildren().addAll(newChatButton, importButton, historyTitle, historyScroll);
        root.setLeft(historyPane);

        VBox chatArea = new VBox(10);
        chatArea.getStyleClass().add("ai-chat-main");
        chatArea.setMinHeight(0);
        javafx.scene.layout.Region toolbarSpacer = new javafx.scene.layout.Region();
        HBox.setHgrow(toolbarSpacer, Priority.ALWAYS);
        HBox toolbar = new HBox(8, runtimeLabel, toolbarSpacer, stopButton, retryButton, preview,
                memoryButton, settingsButton);
        toolbar.setAlignment(Pos.CENTER_LEFT);
        runtimeLabel.getStyleClass().add("label-info");
        stopButton.getStyleClass().addAll("modern-button", "button-default");
        retryButton.getStyleClass().addAll("modern-button", "button-default");
        memoryButton.getStyleClass().addAll("modern-button", "button-quiet");
        settingsButton.getStyleClass().addAll("modern-button", "button-quiet");
        setRunControls(false, false);
        runtimeLabel.setId("agent-runtime");
        preview.setId("agent-preview");
        memoryButton.setId("agent-memory");
        settingsButton.setId("agent-settings");
        stopButton.setId("agent-stop");
        retryButton.setId("agent-retry");
        preview.setSelected(true);
        settingsButton.setDisable(onOpenSettings == null);
        settingsButton.setOnAction(event -> {
            if (onOpenSettings != null) {
                onOpenSettings.run();
            }
        });
        stopButton.setOnAction(event -> stop());
        retryButton.setOnAction(event -> retry());
        memoryButton.setOnAction(event -> showMemoryDialog());

        welcomeTitle.getStyleClass().add("ai-welcome-title");
        welcomeSub.getStyleClass().add("ai-welcome-sub");
        welcomeSub.setWrapText(true);
        welcomeSub.setMaxWidth(520);
        welcomeSub.setAlignment(Pos.CENTER);
        welcomeBox.setAlignment(Pos.CENTER);
        welcomeBox.getChildren().addAll(welcomeTitle, welcomeSub);

        messagesBox.setPadding(new Insets(10, 20, 10, 20));
        messagesBox.setId("agent-messages");
        messagesScroll = new ScrollPane(messagesBox);
        messagesScroll.setFitToWidth(true);
        messagesScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        messagesScroll.getStyleClass().add("ai-messages-scroll");
        messagesScroll.setMinHeight(0);
        VBox.setVgrow(messagesScroll, Priority.ALWAYS);

        VBox contentStack = new VBox(welcomeBox, messagesScroll);
        VBox.setVgrow(contentStack, Priority.ALWAYS);
        contentStack.setAlignment(Pos.CENTER);
        contentStack.setMinHeight(0);
        VBox.setVgrow(messagesScroll, Priority.ALWAYS);

        input.setId("agent-input");
        input.setWrapText(true);
        input.setPrefRowCount(2);
        input.getStyleClass().add("ai-input-area");
        input.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == javafx.scene.input.KeyCode.ENTER && !event.isShiftDown()) {
                event.consume();
                send();
            }
        });
        HBox.setHgrow(input, Priority.ALWAYS);
        sendButton.setId("agent-send");
        sendButton.getStyleClass().add("ai-send-button");
        sendButton.setFocusTraversable(false);
        imageButton.setText(t("agent.image.attach"));
        imageButton.setFocusTraversable(false);
        sendButton.setOnAction(event -> send());
        renderAttachment();
        imageButton.getStyleClass().addAll("modern-button", "button-quiet");
        imageButton.setOnAction(event -> chooseImage());
        attachmentLabel.getStyleClass().add("label-info");
        Button removeImage = new Button("✕");
        removeImage.getStyleClass().addAll("modern-button", "button-quiet", "button-icon");
        removeImage.setOnAction(event -> {
            pendingImage = null;
            renderAttachment();
        });
        attachmentRow.getChildren().addAll(attachmentLabel, removeImage);
        attachmentRow.setVisible(false);
        attachmentRow.setManaged(false);
        VBox inputStack = new VBox(6, attachmentRow);
        HBox inputCard = new HBox(8, imageButton, input, sendButton);
        inputCard.getStyleClass().add("ai-input-card");
        inputCard.setAlignment(Pos.CENTER_LEFT);
        inputCard.setMaxWidth(800);
        inputStack.getChildren().add(inputCard);
        HBox inputWrapper = new HBox(inputStack);
        inputWrapper.setAlignment(Pos.CENTER);
        HBox.setHgrow(inputCard, Priority.ALWAYS);
        HBox.setHgrow(inputStack, Priority.ALWAYS);

        statusLabel.setId("agent-status");
        chatArea.getChildren().addAll(toolbar, contentStack, inputWrapper, statusLabel);
        root.setCenter(chatArea);
        updateTexts();
    }

    /** 仅测试可见：最近一次实际提交的请求（用于验证历史/conversationId/预授权上下文）。 */
    AgentRequest lastRequestForTesting() {
        return lastRequest;
    }

    private void newConversation() {
        current = new Conversation("c" + (++conversationSeq));
        currentSessionId = null;
        currentAnswer = null;
        conversations.add(0, current);
        renderMessages();
        renderHistory();
        if (messagesScroll != null) {
            messagesScroll.setVisible(false);
            messagesScroll.setManaged(false);
        }
        welcomeBox.setVisible(true);
        welcomeBox.setManaged(true);
        statusLabel.setText(readyText());
    }

    private void renderMessages() {
        messagesBox.getChildren().clear();
        currentAnswer = null;
        for (Message message : current.messages) {
            if (message.user) {
                addUserBubble(message.text.toString());
            } else {
                currentAnswer = addAiBubble(message.text.toString());
            }
        }
        boolean empty = current.messages.isEmpty();
        welcomeBox.setVisible(empty);
        welcomeBox.setManaged(empty);
        if (messagesScroll != null) {
            messagesScroll.setVisible(!empty);
            messagesScroll.setManaged(!empty);
        }
    }

    private void renderHistory() {
        historyList.getChildren().clear();
        if (conversations.isEmpty()) {
            Label empty = new Label(t("ai.chat.history.empty"));
            empty.getStyleClass().add("ai-history-empty");
            historyList.getChildren().add(empty);
            return;
        }
        for (Conversation conversation : conversations) {
            String title = conversation.title == null || conversation.title.isBlank()
                    ? t("ai.chat.untitled") : conversation.title;
            Button item = new Button(conversation.legacy
                    ? t("agent.history.legacy") + title : title);
            item.getStyleClass().add("ai-history-item");
            item.setMaxWidth(Double.MAX_VALUE);
            item.setAlignment(Pos.CENTER_LEFT);
            if (conversation == current) {
                item.getStyleClass().add("ai-history-item-active");
            }
            item.setOnAction(event -> loadConversation(conversation));
            if (!conversation.legacy && conversation.persistedId != null) {
                javafx.scene.control.MenuItem deleteItem =
                        new javafx.scene.control.MenuItem(t("agent.history.delete"));
                deleteItem.setOnAction(event -> confirmDelete(conversation));
                javafx.scene.control.MenuButton more = new javafx.scene.control.MenuButton("⋯",
                        null, deleteItem);
                more.getStyleClass().add("ai-history-more");
                HBox.setHgrow(item, Priority.ALWAYS);
                HBox row = new HBox(4, item, more);
                row.setAlignment(Pos.CENTER_LEFT);
                row.setMaxWidth(Double.MAX_VALUE);
                historyList.getChildren().add(row);
            } else {
                historyList.getChildren().add(item);
            }
        }
    }

    private void loadConversation(Conversation conversation) {
        current = conversation;
        currentSessionId = conversation.sessionId;
        renderMessages();
        renderHistory();
        if (conversation.legacy) {
            statusLabel.setText(t("agent.history.legacy.note"));
        } else {
            statusLabel.setText(readyText());
        }
    }

    /** 载入本合并页自己持久化的新对话（AgentConversationStore）。 */
    private void loadPersistedConversations() {
        if (plan == null || plan.getName() == null || plan.getName().isBlank()) {
            return;
        }
        AgentConversationStore.Snapshot snapshot;
        try {
            snapshot = AgentConversationStore.snapshot(plan.getName());
        } catch (RuntimeException failure) {
            util.AppLog.warn("读取 AI 教练历史失败：" + failure.getMessage());
            statusLabel.setText(t("agent.history.load.failed"));
            return;
        }
        if (snapshot.loadFailed()) {
            statusLabel.setText(t("agent.history.load.failed"));
            return;
        }
        for (AgentConversationStore.Conversation entry : snapshot.conversations()) {
            boolean exists = conversations.stream()
                    .anyMatch(c -> entry.id().equals(c.persistedId));
            if (exists) {
                continue;
            }
            Conversation conversation = new Conversation("saved-" + entry.id());
            conversation.persistedId = entry.id();
            conversation.title = entry.title();
            for (AgentConversationStore.Message message : entry.messages()) {
                conversation.messages.add(new Message("user".equals(message.role()), message.content()));
            }
            conversations.add(conversation);
        }
        renderHistory();
    }

    /** 保存当前对话（仅本页新建的持久化对话；旧记录只读）。 */
    private void persistCurrent() {
        if (current == null || current.legacy || current.persistedId == null
                || plan == null || plan.getName() == null || plan.getName().isBlank()) {
            return;
        }
        List<AgentConversationStore.Message> messages = new ArrayList<>();
        for (Message message : current.messages) {
            if (message.text.length() > 0) {
                messages.add(new AgentConversationStore.Message(
                        message.user ? "user" : "assistant", message.text.toString()));
            }
        }
        boolean saved = AgentConversationStore.save(plan.getName(), current.persistedId,
                current.title, messages);
        if (!saved) {
            statusLabel.setText(t("agent.history.save.failed"));
        }
    }

    private void confirmDelete(Conversation conversation) {
        if (conversation == null || conversation.legacy || conversation.persistedId == null) {
            return;
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.setTitle(t("agent.history.delete"));
        confirm.setHeaderText(t("agent.history.delete.confirm"));
        confirm.setContentText(conversation.title == null ? "" : conversation.title);
        confirm.showAndWait().filter(button -> button == ButtonType.OK).ifPresent(button -> {
            try {
                AgentConversationStore.delete(plan.getName(), conversation.persistedId);
                conversations.remove(conversation);
                if (conversation == current) {
                    newConversation();
                } else {
                    renderHistory();
                }
                statusLabel.setText(t("agent.history.deleted"));
            } catch (RuntimeException failure) {
                statusLabel.setText(t("agent.status.error") + ": " + failure.getMessage());
            }
        });
    }

    /** 导入旧 AI 分析（AiChatStore）历史对话；默认构造时自动执行，返回新导入条数。 */
    public int importLegacyConversations() {
        if (plan == null || plan.getName() == null || plan.getName().isBlank()) {
            return 0;
        }
        int imported = 0;
        try {
            List<AiChatStore.Conversation> old = AiChatStore.listConversations(plan.getName());
            for (AiChatStore.Conversation entry : old) {
                String legacyId = "legacy-" + entry.id();
                if (!importedLegacyIds.add(legacyId)) {
                    continue;
                }
                List<AiChatStore.Message> messages;
                try {
                    messages = AiChatStore.loadConversation(plan.getName(), entry.id());
                } catch (RuntimeException failure) {
                    util.AppLog.warn("导入旧 AI 对话失败：" + failure.getMessage());
                    continue;
                }
                if (messages == null || messages.isEmpty()) {
                    continue;
                }
                Conversation conversation = new Conversation(legacyId);
                conversation.legacy = true;
                conversation.title = entry.title();
                for (AiChatStore.Message message : messages) {
                    conversation.messages.add(new Message("user".equals(message.role()),
                            message.content()));
                }
                conversations.add(conversation);
                imported++;
            }
            renderHistory();
            if (imported > 0) {
                statusLabel.setText(t("agent.history.imported"));
            }
        } catch (RuntimeException failure) {
            util.AppLog.warn("读取旧 AI 对话列表失败：" + failure.getMessage());
        }
        return imported;
    }

    private void chooseImage() {
        javafx.stage.FileChooser chooser = new javafx.stage.FileChooser();
        chooser.setTitle(t("agent.image.choose"));
        chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter(
                t("agent.image.filter"), "*.png", "*.jpg", "*.jpeg", "*.webp", "*.bmp"));
        javafx.stage.Window window = ownerScene == null || ownerScene.get() == null
                ? null : ownerScene.get().getWindow();
        java.io.File file = chooser.showOpenDialog(window);
        if (file == null) {
            return;
        }
        if (!file.isFile() || file.length() > 8L * 1024 * 1024) {
            Alert alert = new Alert(Alert.AlertType.WARNING);
            alert.setTitle(t("agent.image.attach"));
            alert.setHeaderText(null);
            alert.setContentText(t("agent.image.invalid"));
            alert.showAndWait();
            return;
        }
        pendingImage = file;
        renderAttachment();
    }

    private void renderAttachment() {
        boolean visible = pendingImage != null;
        attachmentRow.setVisible(visible);
        attachmentRow.setManaged(visible);
        if (visible) {
            attachmentLabel.setText(t("agent.image.selected") + ": " + pendingImage.getName());
        }
    }

    private void send() {
        String text = input.getText() == null ? "" : input.getText().trim();
        if (text.isEmpty() && pendingImage == null) {
            return;
        }
        if (text.isEmpty()) {
            text = t("agent.image.default.prompt");
        }
        if (current == null) {
            newConversation();
        }
        if (current.persistedId == null) {
            current.persistedId = java.util.UUID.randomUUID().toString();
        }
        List<AgentRequest.Turn> history = historyTurns();
        AgentRequest request = AgentRequest.of(Database.DEFAULT_PROFILE_ID, text)
                .withPlanName(plan == null ? null : plan.getName())
                .withConversationId(current.persistedId)
                .withHistory(history);
        if (pendingImage != null) {
            request = request.withImage(pendingImage.toPath())
                    .withDataGrant(request.dataGrant().withAttachments(true));
        }
        if (preview.isSelected()) {
            AgentPreviewPolicy.Decision decision = previewDecision(request);
            if (!decision.authorized()) {
                // fail-closed：预览构建异常或用户取消都不得发送；异常时保留输入便于重试。
                if (decision.failed()) {
                    showPreviewFailure();
                }
                return;
            }
            request = request.withPrebuiltContext(decision.text());
        }
        input.clear();
        java.io.File sentImage = pendingImage;
        pendingImage = null;
        renderAttachment();
        completedToolNames.clear();
        current.messages.add(new Message(true, text));
        if (current.title == null || current.title.isBlank()) {
            current.title = text.length() > 18 ? text.substring(0, 18) + "…" : text;
        }
        currentAnswer = addAiBubble("");
        current.messages.add(new Message(false, ""));
        // 3.2.2：发送后立刻切到会话区；欢迎占位不能继续盖住回答
        welcomeBox.setVisible(false);
        welcomeBox.setManaged(false);
        if (messagesScroll != null) {
            messagesScroll.setVisible(true);
            messagesScroll.setManaged(true);
            messagesScroll.setVvalue(1.0);
        }
        persistCurrent();
        renderHistory();
        try {
            lastRequest = request;
            currentSessionId = gateway.submit(request);
            current.sessionId = currentSessionId;
            statusLabel.setText(t("agent.status.running"));
            setRunControls(true, false);
        } catch (RuntimeException ex) {
            statusLabel.setText(t("agent.status.error") + ": " + ex.getMessage());
            setRunControls(false, true);
        }
    }

    /** 预览决策：只经 AgentPreviewPolicy（fail-closed）授权；异常/取消不发送。 */
    private AgentPreviewPolicy.Decision previewDecision(AgentRequest request) {
        return AgentPreviewPolicy.authorize(preview.isSelected(),
                () -> new ContextBuilder(gateway.toolRegistry(), memoryService,
                        ContextBuilder.DEFAULT_MAX_CHARS).build(request),
                built -> showPreviewDialog(request, built));
    }

    private void showPreviewFailure() {
        statusLabel.setText(t("agent.preview.failed"));
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(t("agent.preview.dialog.title"));
        alert.setHeaderText(t("agent.preview.failed"));
        alert.setContentText(t("agent.preview.failed.detail"));
        StyleSupport.applyAlertStyles(alert, ownerScene.get());
        alert.showAndWait();
    }

    /** 弹窗展示完整外发内容（上下文+历史）；返回用户是否确认。 */
    private boolean showPreviewDialog(AgentRequest request, ContextBuilder.BuiltContext built) {
        try {
            String historyText = ContextBuilder.renderHistory(request.history(),
                    AgentRequest.DEFAULT_HISTORY_TURNS, AgentRequest.DEFAULT_HISTORY_CHARS);
            StringBuilder preview = new StringBuilder();
            if (!historyText.isBlank()) {
                preview.append("[对话历史（将作为多轮消息发送）]\n").append(historyText).append('\n');
            }
            if (request.imagePath() != null) {
                preview.append("[图片附件] ").append(request.imagePath().getFileName())
                        .append("（仅发往支持视觉的在线模型；不写入历史文件）\n");
            }
            preview.append(built.text());
            Dialog<Boolean> dialog = new Dialog<>();
            dialog.setTitle(t("agent.preview.dialog.title"));
            StyleSupport.applyDialogStyles(dialog, ownerScene.get());
            TextArea previewArea = new TextArea(preview.toString());
            previewArea.setEditable(false);
            previewArea.setWrapText(true);
            previewArea.setPrefRowCount(18);
            Label sections = new Label("sections: " + String.join(", ", built.sections())
                    + " · history=" + request.history().size());
            sections.setWrapText(true);
            dialog.getDialogPane().setContent(new VBox(8,
                    new Label(t("agent.preview.dialog.header")), previewArea, sections));
            dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
            dialog.setResultConverter(type -> type == ButtonType.OK);
            return Boolean.TRUE.equals(dialog.showAndWait().orElse(false));
        } catch (RuntimeException failure) {
            util.AppLog.warn("外发展示失败（已阻止发送）：" + failure.getMessage());
            return false;
        }
    }

    /** 取当前会话在本轮提问之前的历史（旧→新），按条数+字符预算裁剪。 */
    private List<AgentRequest.Turn> historyTurns() {
        if (current == null || current.messages.isEmpty()) {
            return List.of();
        }
        List<AgentRequest.Turn> turns = new ArrayList<>();
        int from = Math.max(0, current.messages.size() - AgentRequest.DEFAULT_HISTORY_TURNS);
        for (int i = from; i < current.messages.size(); i++) {
            Message message = current.messages.get(i);
            String content = message.text.toString();
            if (content.isBlank()) {
                continue;
            }
            turns.add(new AgentRequest.Turn(message.user ? "user" : "assistant", content));
        }
        // 从最新往旧保留字符预算，再恢复旧→新顺序。
        List<AgentRequest.Turn> trimmed = new ArrayList<>();
        int budget = AgentRequest.DEFAULT_HISTORY_CHARS;
        for (int i = turns.size() - 1; i >= 0; i--) {
            AgentRequest.Turn turn = turns.get(i);
            int size = turn.content().length();
            if (size > budget && !trimmed.isEmpty()) {
                break;
            }
            trimmed.add(0, turn);
            budget -= size;
            if (budget <= 0) {
                break;
            }
        }
        return trimmed;
    }

    private void stop() {
        if (currentSessionId != null) {
            gateway.cancel(currentSessionId);
        }
    }

    private void retry() {
        if (currentSessionId != null) {
            currentAnswer = addAiBubble("");
            current.messages.add(new Message(false, ""));
            currentSessionId = gateway.retry(currentSessionId);
            statusLabel.setText(t("agent.status.running"));
            setRunControls(true, false);
        } else if (lastRequest != null) {
            currentAnswer = addAiBubble("");
            current.messages.add(new Message(false, ""));
            currentSessionId = gateway.submit(lastRequest);
            statusLabel.setText(t("agent.status.running"));
            setRunControls(true, false);
        }
    }

    /** 设置状态行，并同步语义色（成功/部分/错误/取消四态）。 */
    private void setStatus(String text, String stateClass) {
        statusLabel.setText(text);
        statusLabel.getStyleClass().removeAll("agent-status-success", "agent-status-partial",
                "agent-status-error", "agent-status-cancelled");
        if (stateClass != null) {
            statusLabel.getStyleClass().add(stateClass);
        }
    }

    private void onEvent(AgentEvent event) {
        switch (event.type()) {
            case START -> {
                refreshRuntimeLabel();
                setStatus(t("agent.status.running"), null);
                setRunControls(true, false);
            }
            case DELTA -> appendAnswer(event.text());
            case TOOL_CALL -> {
                beginToolStep(event);
                statusLabel.setText(t("agent.tool.call") + ": " + humanToolName(event.toolName()));
            }
            case TOOL_RESULT -> {
                completeToolStep(event);
                addToolCard(event);
                statusLabel.setText(t("agent.tool.result") + ": " + humanToolName(event.toolName()));
            }
            case PROPOSAL -> addProposalCard(event);
            case DONE -> {
                String status = "SUCCESS";
                java.util.List<String> failures = java.util.List.of();
                java.util.List<String> missing = java.util.List.of();
                try {
                    if (event.payloadJson() != null) {
                        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(event.payloadJson()));
                        String raw = SimpleJson.string(payload, "status");
                        if (raw != null && !raw.isBlank()) {
                            status = raw.trim().toUpperCase(java.util.Locale.ROOT);
                        }
                        failures = strings(payload, "toolFailures");
                        missing = strings(payload, "requiredMissing");
                    }
                } catch (RuntimeException ignored) {
                    // 旧运行时没有结构化 payload 时按成功处理
                }
                if ("PARTIAL".equals(status)) {
                    setStatus(t("agent.status.partial"), "agent-status-partial");
                    addPartialSummary(failures, missing);
                } else {
                    setStatus(t("agent.status.done"), "agent-status-success");
                }
                renderFinalAnswer();
                setRunControls(false, false);
                persistCurrent();
                renderHistory();
                showLegacyActionsIfAny();
                if (onDataChanged != null) {
                    onDataChanged.run();
                }
            }
            case ERROR -> {
                setStatus(t("agent.status.error") + ": " + event.text(), "agent-status-error");
                setRunControls(false, true);
                persistCurrent();
            }
            case CANCELLED -> {
                setStatus(t("agent.status.cancelled"), "agent-status-cancelled");
                setRunControls(false, true);
                persistCurrent();
            }
            default -> { }
        }
    }

    private static java.util.List<String> strings(Map<String, Object> payload, String key) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Object item : SimpleJson.asArray(payload.get(key))) {
            if (item != null) {
                out.add(String.valueOf(item));
            }
        }
        return out;
    }

    /** 部分完成：显式列出未成功的工具/缺失的必需项，避免用户把 PARTIAL 当完整成功。 */
    private void addPartialSummary(java.util.List<String> failures, java.util.List<String> missing) {
        if (currentAnswer == null) {
            return;
        }
        VBox card = new VBox(4);
        card.getStyleClass().add("agent-evidence");
        Label title = new Label(t("agent.partial.title"));
        title.getStyleClass().add("agent-evidence-tool");
        card.getChildren().add(title);
        if (!completedToolNames.isEmpty()) {
            Label completed = new Label(t("agent.partial.completed")
                    + String.join("、", completedToolNames));
            completed.setWrapText(true);
            completed.getStyleClass().add("agent-evidence-note");
            card.getChildren().add(completed);
        }
        if (!failures.isEmpty()) {
            Label failed = new Label(t("agent.partial.failed") + String.join("、", failures));
            failed.setWrapText(true);
            failed.getStyleClass().add("agent-evidence-note");
            card.getChildren().add(failed);
        }
        if (!missing.isEmpty()) {
            Label required = new Label(t("agent.partial.missing") + String.join("、", missing));
            required.setWrapText(true);
            required.getStyleClass().add("agent-evidence-note");
            card.getChildren().add(required);
        }
        if (failures.isEmpty() && missing.isEmpty()) {
            Label detail = new Label(t("agent.partial.detail"));
            detail.setWrapText(true);
            detail.getStyleClass().add("agent-evidence-note");
            card.getChildren().add(detail);
        }
        currentAnswer.getChildren().add(card);
    }

    /** 最终回答用结构化正文渲染；短回答保持气泡，长回答进入阅读版式。 */
    private void renderFinalAnswer() {
        if (currentAnswer == null || currentAnswer.getChildren().isEmpty()) {
            return;
        }
        Node first = currentAnswer.getChildren().get(0);
        if (!(first instanceof Label label)) {
            return;
        }
        String clean = sanitizeForDisplay(label.getText());
        clean = clean.replaceAll("——\\s*([^—\\n]{2,40})\\s*——", "\n\n## $1\n\n");
        label.setText(clean);
        boolean longText = clean.length() > 180 || clean.contains("\n")
                || clean.contains("## ") || clean.contains("- ");
        if (!longText) {
            return;
        }
        ui.content.ContentDocument document = ui.content.MarkdownContentParser
                .parse(clean, null);
        Node rendered = ui.content.ContentRenderer.render(document);
        currentAnswer.getChildren().set(0, rendered);
    }

    /**
     * 清理内部协议字段：hash、proposalId、runId、algorithmVersion、协议标记。
     * 描述性内容保留；数据依据由工具卡/证据区负责，不在正文里堆技术字段。
     */
    static String sanitizeForDisplay(String text) {
        if (text == null) {
            return "";
        }
        String clean = text;
        clean = clean.replaceAll("(?i)\\b(sha-?256|sha-?1|md5|hash)\\s*[:=：]\\s*[0-9a-f]{16,}\\b", " ");
        clean = clean.replaceAll("(?i)\\b[0-9a-f]{32,}\\b", " ");
        clean = clean.replaceAll("(?i)\\b(proposalId|proposal_id|runId|run_id|eventId|event_id|toolCallId|tool_call_id)\\s*[:=：]\\s*[A-Za-z0-9_-]+", " ");
        clean = clean.replaceAll("(?i)(算法版本|algorithm\\s*version)\\s*[:：]\\s*\\S+", " ");
        clean = clean.replaceAll("(?i)\\bALG-\\d+\\b", " ");
        clean = clean.replaceAll("(?i)\\bINSUFFICIENT\\b",
                util.LanguageManager.getInstance().getString("agent.data.insufficient"));
        clean = clean.replace("N/A", "—");
        clean = clean.replaceAll("[（(]\\s*[）)]", "").replaceAll("\\s+——", " ——");
        clean = clean.replaceAll("(?i)\\balgorithm_?version\\s*[:=：]\\s*[A-Za-z0-9_.-]+", " ");
        clean = clean.replaceAll("(?i)\\b[A-Z]{2,}-ALG-[A-Z0-9-]+(?:\\s*v?[0-9.]+)?\\b", " ");
        clean = clean.replaceAll("\\[(TOOL_CALL|TOOL_RESULT|PROPOSAL|AGENT_ACTION)\\]", " ");
        clean = clean.replaceAll("[ \\t]{2,}", " ").replaceAll(" *\\n *", "\n").trim();
        return clean;
    }

    /** 提案前后对照：只展示当前值与提案值，不写入任何数据。 */
    private Node proposalDiff(application.ProposalService.ScheduleAdjustment payload) {
        HBox row = new HBox(10);
        row.getStyleClass().add("agent-diff");
        VBox before = diffColumn(t("agent.proposal.before"), payload.exerciseName(),
                util.Units.formatWeightCompact(payload.fromWeightKg()) + " kg", false);
        VBox after = diffColumn(t("agent.proposal.after"), payload.exerciseName(),
                util.Units.formatWeightCompact(payload.toWeightKg()) + " kg", true);
        double delta = payload.toWeightKg() - payload.fromWeightKg();
        Label deltaLabel = new Label(java.text.MessageFormat.format(t("agent.proposal.delta"),
                (delta > 0 ? "+" : delta < 0 ? "−" : "") + util.Units.formatWeightCompact(Math.abs(delta))));
        deltaLabel.getStyleClass().add(delta == 0 ? "agent-diff-line" : "agent-diff-add");
        after.getChildren().add(deltaLabel);
        HBox.setHgrow(before, Priority.ALWAYS);
        HBox.setHgrow(after, Priority.ALWAYS);
        row.getChildren().addAll(before, after);
        return row;
    }

    private VBox diffColumn(String caption, String exercise, String weight, boolean after) {
        VBox column = new VBox(3);
        column.getStyleClass().add("agent-diff-col");
        Label cap = new Label(caption);
        cap.getStyleClass().add("agent-diff-cap");
        Label name = new Label(java.text.MessageFormat.format(t("agent.proposal.action"), exercise));
        name.getStyleClass().add("agent-diff-line");
        Label value = new Label(java.text.MessageFormat.format(t("agent.proposal.weight"), weight));
        value.getStyleClass().add(after ? "agent-diff-add" : "agent-diff-line");
        column.getChildren().addAll(cap, name, value);
        return column;
    }

    private void addProposalCard(AgentEvent event) {
        String proposalId = null;
        try {
            if (event.payloadJson() != null) {
                Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(event.payloadJson()));
                proposalId = SimpleJson.string(payload, "proposalId");
            }
        } catch (RuntimeException ignored) {
        }
        VBox card = new VBox(0);
        card.getStyleClass().add("agent-proposal");
        HBox head = new HBox(8);
        head.getStyleClass().add("agent-proposal-head");
        Label proposalTitle = new Label(t("agent.proposal.title"));
        proposalTitle.getStyleClass().add("agent-proposal-title");
        javafx.scene.layout.Region headSpacer = new javafx.scene.layout.Region();
        HBox.setHgrow(headSpacer, Priority.ALWAYS);
        Label pending = new Label(t("agent.proposal.pending"));
        pending.getStyleClass().addAll("v2-pill", "v2-pill-warning");
        head.getChildren().addAll(proposalTitle, headSpacer, pending);

        VBox bodyBox = new VBox(10);
        bodyBox.getStyleClass().add("agent-proposal-body");
        java.util.Optional<application.ProposalService.ProposalView> view = java.util.Optional.empty();
        if (proposalId != null) {
            try {
                view = gateway.proposalView(proposalId);
            } catch (RuntimeException ignored) {
                // 提案可能已被拒绝/过期：退回文本预览，不阻断对话
            }
        }
        if (view.isPresent() && view.get().payload() != null) {
            bodyBox.getChildren().add(proposalDiff(view.get().payload()));
        } else {
            Label text = new Label(event.text());
            text.setWrapText(true);
            text.getStyleClass().add("agent-evidence-note");
            bodyBox.getChildren().add(text);
        }
        card.getChildren().addAll(head, bodyBox);
        String id = proposalId;
        Button accept = new Button(t("agent.proposal.accept"));
        Button reject = new Button(t("agent.proposal.reject"));
        accept.getStyleClass().add("modern-button");
        reject.getStyleClass().add("modern-button");
        accept.setOnAction(a -> {
            try {
                if (id != null) {
                    gateway.confirmProposal(id);
                    statusLabel.setText(t("agent.proposal.applied"));
                    if (onDataChanged != null) {
                        onDataChanged.run();
                    }
                }
            } catch (RuntimeException ex) {
                statusLabel.setText(t("agent.status.error") + ": " + ex.getMessage());
            }
        });
        reject.setOnAction(a -> {
            try {
                if (id != null) {
                    gateway.rejectProposal(id);
                    statusLabel.setText(t("agent.proposal.rejected"));
                }
            } catch (RuntimeException ex) {
                statusLabel.setText(t("agent.status.error") + ": " + ex.getMessage());
            }
        });
        HBox foot = new HBox(8, accept, reject);
        foot.getStyleClass().add("agent-proposal-foot");
        card.getChildren().add(foot);
        if (currentAnswer != null) {
            currentAnswer.getChildren().add(card);
        }
    }

    private VBox addUserBubble(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMaxWidth(640);
        label.getStyleClass().addAll("chat-bubble", "chat-bubble-user");
        HBox row = new HBox(label);
        row.setAlignment(Pos.CENTER_RIGHT);
        row.setMaxWidth(Double.MAX_VALUE);
        messagesBox.getChildren().add(row);
        return new VBox(row);
    }

    private VBox addAiBubble(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMaxWidth(620);
        label.getStyleClass().addAll("chat-bubble", "chat-bubble-ai");
        VBox box = new VBox(6, label);
        HBox row = new HBox(box);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setMaxWidth(Double.MAX_VALUE);
        messagesBox.getChildren().add(row);
        return box;
    }

    private void appendAnswer(String text) {
        if (text == null || currentAnswer == null || currentAnswer.getChildren().isEmpty()
                || current.messages.isEmpty()) {
            return;
        }
        Node first = currentAnswer.getChildren().get(0);
        if (first instanceof Label label) {
            label.setText(label.getText() + text);
            Message message = current.messages.get(current.messages.size() - 1);
            if (!message.user) {
                message.text.append(text);
            }
        }
    }

    /** 旧 APP ACTIONS 兼容：仅展示动作并等待用户确认，不自动写数据。 */
    private void showLegacyActionsIfAny() {
        if (agentHandler == null || currentAnswer == null || current.messages.isEmpty()) {
            return;
        }
        String answer = "";
        for (int i = current.messages.size() - 1; i >= 0; i--) {
            if (!current.messages.get(i).user) {
                answer = current.messages.get(i).text.toString();
                break;
            }
        }
        var actions = LegacyActionBridge.actions(answer);
        if (actions.isEmpty()) {
            return;
        }
        VBox card = new VBox(6);
        card.setId("agent-action-card");
        card.getStyleClass().add("panel");
        card.setPadding(new Insets(8));
        Label title = new Label(t("agent.actions.title"));
        title.getStyleClass().add("label-warning");
        Label body = new Label(LegacyActionBridge.describeAll(actions));
        body.setWrapText(true);
        Button confirm = new Button(t("agent.actions.confirm"));
        Button cancel = new Button(t("agent.actions.cancel"));
        confirm.getStyleClass().add("modern-button");
        cancel.getStyleClass().add("modern-button");
        confirm.setOnAction(event -> {
            confirm.setDisable(true);
            cancel.setDisable(true);
            VBox results = new VBox(4);
            lastChangeSet = new LegacyChangeSet(java.util.UUID.randomUUID().toString());
            for (AiAgentParser.Action action : actions) {
                try {
                    LegacyActionBridge.ExecutionResult result = LegacyActionBridge.executeWithUndo(
                            action, agentHandler, plan);
                    Label line = new Label("• " + result.message());
                    if (result.change() != null) {
                        lastChangeSet.add(result.change());
                    }
                    line.setWrapText(true);
                    results.getChildren().add(line);
                } catch (RuntimeException failure) {
                    Label line = new Label(t("agent.actions.failed") + ": " + failure.getMessage());
                    line.setWrapText(true);
                    results.getChildren().add(line);
                }
            }
            if (lastChangeSet != null && !lastChangeSet.isEmpty()) {
                Button undo = new Button(t("agent.actions.undo"));
                undo.getStyleClass().add("modern-button");
                undo.setOnAction(undoEvent -> {
                    undo.setDisable(true);
                    LegacyChangeSet.UndoOutcome outcome = lastChangeSet.undoAll();
                    results.getChildren().add(new Label(outcome.clean()
                            ? t("agent.actions.undone")
                            : String.format(t("agent.actions.undo.conflict"),
                                    outcome.undone(), outcome.conflicts())));
                    for (String detail : outcome.details()) {
                        Label line = new Label(detail);
                        line.setWrapText(true);
                        line.getStyleClass().add("label-warning");
                        results.getChildren().add(line);
                    }
                    if (onDataChanged != null) {
                        onDataChanged.run();
                    }
                });
                results.getChildren().add(undo);
            }
            card.getChildren().add(results);
            if (onDataChanged != null) {
                onDataChanged.run();
            }
        });
        cancel.setOnAction(event -> {
            confirm.setDisable(true);
            cancel.setDisable(true);
            card.getChildren().add(new Label(t("agent.actions.cancelled")));
        });
        card.getChildren().addAll(title, body, new HBox(8, confirm, cancel));
        currentAnswer.getChildren().add(card);
    }

    /** 真实工具事件驱动的时间线：开始/完成/失败与耗时都来自 AgentEvent.at。 */
    private void beginToolStep(AgentEvent event) {
        if (currentAnswer == null) {
            return;
        }
        HBox row = new HBox(8);
        row.getStyleClass().add("agent-tool-step");
        Label dot = new Label("●");
        dot.getStyleClass().add("agent-tool-step-dot");
        Label name = new Label(humanToolName(event.toolName()));
        name.getStyleClass().add("agent-tool-step-name");
        Label state = new Label(t("agent.tool.running"));
        state.getStyleClass().add("agent-tool-step-state");
        Label elapsed = new Label("—");
        elapsed.getStyleClass().add("agent-tool-step-elapsed");
        HBox.setHgrow(name, Priority.ALWAYS);
        row.getChildren().addAll(dot, name, state, elapsed);
        ToolStep step = new ToolStep(row, state, elapsed, parseInstant(event.at()));
        toolStepQueues.computeIfAbsent(event.toolName() == null ? "" : event.toolName(),
                key -> new java.util.ArrayDeque<>()).add(step);
        currentAnswer.getChildren().add(row);
        ui.motion.Motion.toolStep(row);
    }

    private void completeToolStep(AgentEvent event) {
        java.util.ArrayDeque<ToolStep> queue = toolStepQueues.get(
                event.toolName() == null ? "" : event.toolName());
        ToolStep step = queue == null ? null : queue.poll();
        if (step == null) {
            return;
        }
        ToolResultPresenter.Summary summary = ToolResultPresenter.parse(event.toolName(), event.payloadJson());
        step.state.setText(summary.ok() ? t("agent.tool.done")
                : "PARTIAL".equalsIgnoreCase(summary.completeness()) ? t("agent.tool.partial") : t("agent.tool.error"));
        if (summary.ok()) {
            completedToolNames.add(humanToolName(event.toolName()));
        }
        step.state.getStyleClass().add(summary.ok() ? "agent-tool-step-done" : "agent-tool-step-failed");
        java.time.Instant end = parseInstant(event.at());
        if (step.started != null && end != null) {
            long ms = java.time.Duration.between(step.started, end).toMillis();
            step.elapsed.setText(ms < 1000 ? ms + " ms" : String.format(java.util.Locale.ROOT, "%.1f s", ms / 1000.0));
        }
    }

    private static java.time.Instant parseInstant(String value) {
        try {
            return value == null ? null : java.time.Instant.parse(value);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private record ToolStep(HBox row, Label state, Label elapsed, java.time.Instant started) {
    }

    private void addToolCard(AgentEvent event) {
        ui.agent.ToolResultPresenter.Summary summary = ToolResultPresenter.parse(
                event.toolName(), event.payloadJson());
        VBox card = new VBox(6);
        card.setId("agent-tool-result-card");
        card.getStyleClass().add("panel");
        card.setPadding(new Insets(8));
        String toolName = humanToolName(summary.tool());
        Label title = new Label((summary.ok() ? "✓ " : "! ") + toolName
                + "  ·  " + completenessText(summary.completeness()));
        title.getStyleClass().add(summary.ok() ? "label-bold-13" : "label-warning");
        card.getChildren().add(title);
        if (summary.evidenceCount() > 0 || summary.asOf() != null
                || (summary.algorithmVersion() != null && !summary.algorithmVersion().isBlank())) {
            StringBuilder basis = new StringBuilder(t("agent.tool.basis"));
            basis.append(" ").append(summary.evidenceCount()).append(" ").append(t("agent.tool.evidence.unit"));
            if (summary.asOf() != null) {
                basis.append("  ·  ").append(summary.asOf());
            }
            Label evidence = new Label(basis.toString());
            evidence.getStyleClass().add("content-evidence-line");
            card.getChildren().add(evidence);
        }
        if (!summary.metrics().isEmpty()) {
            HBox metrics = new HBox(10);
            for (ToolResultPresenter.Metric metric : summary.metrics()) {
                Label chip = new Label(metric.key() + ": " + formatMetric(metric.value()));
                chip.getStyleClass().add("label-info");
                metrics.getChildren().add(chip);
            }
            card.getChildren().add(metrics);
        }
        if (!summary.muscleSets().isEmpty()) {
            CategoryAxis x = new CategoryAxis();
            NumberAxis y = new NumberAxis();
            y.setLabel(t("agent.tool.sets"));
            BarChart<String, Number> chart = new BarChart<>(x, y);
            chart.setLegendVisible(false);
            chart.setPrefHeight(180);
            XYChart.Series<String, Number> series = new XYChart.Series<>();
            for (var entry : summary.muscleSets().entrySet()) {
                series.getData().add(new XYChart.Data<>(entry.getKey(), entry.getValue()));
            }
            chart.getData().add(series);
            card.getChildren().add(chart);
        }
        if (summary.needsConfirmation()) {
            Label waiting = new Label(t("agent.tool.needs.confirmation"));
            waiting.getStyleClass().add("label-warning");
            card.getChildren().add(waiting);
        }
        VBox detailsBox = new VBox(3);
        detailsBox.getChildren().addAll(
                new Label(t("agent.tool.details.tool") + ": " + (summary.tool() == null ? "—" : summary.tool())),
                new Label(t("agent.tool.details.completeness") + ": " + summary.completeness()),
                new Label(t("agent.tool.details.evidence") + ": " + summary.evidenceCount()),
                new Label(t("agent.tool.details.algorithm") + ": "
                        + (summary.algorithmVersion() == null || summary.algorithmVersion().isBlank()
                        ? "—" : summary.algorithmVersion())),
                new Label(t("agent.tool.details.asof") + ": " + (summary.asOf() == null ? "—" : summary.asOf())));
        for (javafx.scene.Node node : detailsBox.getChildren()) {
            if (node instanceof Label label) {
                label.getStyleClass().add("content-evidence-line");
                label.setWrapText(true);
            }
        }
        javafx.scene.control.TitledPane details = new javafx.scene.control.TitledPane(
                t("agent.tool.details"), detailsBox);
        details.setExpanded(false);
        details.getStyleClass().add("agent-tool-details");
        card.getChildren().add(details);
        if (currentAnswer == null) {
            messagesBox.getChildren().add(card);
        } else {
            currentAnswer.getChildren().add(card);
        }
        ui.motion.Motion.toolStep(card);
    }

    private String humanToolName(String tool) {
        if (tool == null || tool.isBlank()) {
            return t("agent.tool.unknown");
        }
        String key = "agent.tool.name." + tool.replace(' ', '_');
        String localized = t(key);
        if (localized != null && !localized.equals(key)) {
            return localized;
        }
        return tool.replace('_', ' ');
    }

    private String completenessText(String completeness) {
        if (completeness == null) {
            return "";
        }
        return switch (completeness) {
            case "COMPLETE" -> t("agent.tool.complete");
            case "PARTIAL" -> t("agent.tool.partial");
            case "INSUFFICIENT" -> t("agent.data.insufficient");
            default -> completeness;
        };
    }

    private static String formatMetric(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    private void addToolLine(String text) {
        if (currentAnswer == null) {
            return;
        }
        Label label = new Label(text);
        label.setWrapText(true);
        label.getStyleClass().add("label-info");
        currentAnswer.getChildren().add(label);
    }

    private void showMemoryDialog() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(t("agent.memory"));
        StyleSupport.applyDialogStyles(dialog, ownerScene.get());
        ListView<MemoryService.MemoryEntry> list = new ListView<>();
        list.setPrefHeight(260);
        try {
            list.getItems().setAll(memoryService.listActive(Database.DEFAULT_PROFILE_ID));
        } catch (RuntimeException ignored) {
        }
        list.setCellFactory(view -> new javafx.scene.control.ListCell<>() {
            @Override protected void updateItem(MemoryService.MemoryEntry item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.category() + " · " + item.memoryKey()
                        + " = " + item.value());
            }
        });
        TextField keyField = new TextField();
        keyField.setPromptText(t("agent.memory.key"));
        TextField valueField = new TextField();
        valueField.setPromptText(t("agent.memory.value"));
        ComboBox<MemoryService.Category> categoryBox = new ComboBox<>();
        categoryBox.getItems().addAll(MemoryService.Category.values());
        categoryBox.setValue(MemoryService.Category.PREFERENCE);
        Button add = new Button(t("agent.memory.add"));
        Button delete = new Button(t("agent.memory.delete"));
        Runnable reload = () -> {
            try {
                list.getItems().setAll(memoryService.listActive(Database.DEFAULT_PROFILE_ID));
            } catch (RuntimeException ignored) {
            }
        };
        add.setOnAction(event -> {
            try {
                memoryService.remember(Database.DEFAULT_PROFILE_ID, categoryBox.getValue(),
                        keyField.getText(), valueField.getText(), "user",
                        MemoryService.Confidence.USER_CONFIRMED);
                reload.run();
                statusLabel.setText(t("agent.memory.saved"));
            } catch (RuntimeException ex) {
                statusLabel.setText(t("agent.status.error") + ": " + ex.getMessage());
            }
        });
        delete.setOnAction(event -> {
            MemoryService.MemoryEntry selected = list.getSelectionModel().getSelectedItem();
            if (selected == null) {
                return;
            }
            try {
                memoryService.delete(selected.id(), selected.revision());
                reload.run();
                statusLabel.setText(t("agent.memory.deleted"));
            } catch (RuntimeException ex) {
                statusLabel.setText(t("agent.status.error") + ": " + ex.getMessage());
            }
        });
        HBox addRow = new HBox(8, categoryBox, keyField, valueField, add);
        HBox.setHgrow(keyField, Priority.ALWAYS);
        HBox.setHgrow(valueField, Priority.ALWAYS);
        dialog.getDialogPane().setContent(new VBox(8, list, addRow, delete));
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.showAndWait();
    }

    private String t(String key) {
        return language.getString(key);
    }
}