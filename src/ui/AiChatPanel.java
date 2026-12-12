package ui;

import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import model.TrainingPlan;
import model.TrainingSet;
import service.AiAgentParser;
import service.DietPlanStore;
import service.AiAnalysisService;
import service.AiChatService;
import service.AiChatStore;
import util.LanguageManager;

import java.io.File;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import storage.DietStorage;
import storage.TrainingSessionStorage;
import model.TrainingSession;

/**
 * AI 分析对话面板（仿 DeepSeek 布局）：左侧历史会话，右侧欢迎语 + 大输入框 + 对话气泡。
 * 支持固定指令（训练分析/饮食建议）、自由输入与多会话自动保存。
 */
public final class AiChatPanel {

    private final TrainingPlan plan;
    private final Scene ownerScene;
    private final AiAgentHandler agentHandler;
    private File pendingImage;
    private String pendingReference;
    private String pendingReferenceLabel;
    private MenuItem imageCommandItem;
    private HBox attachmentBox;
    private Label attachmentLabel;
    private final java.util.List<Runnable> undoActions = new java.util.ArrayList<>();
    private Button undoButton;
    private final LanguageManager languageManager = LanguageManager.getInstance();

    private final List<AiChatStore.Message> history = new ArrayList<>();
    private String conversationId;

    private final VBox historyList = new VBox(2);
    private VBox historyPane;
    private Button sidebarToggleButton;
    private boolean historyVisible = true;
    private final ScrollPane historyScroll = new ScrollPane(historyList);
    private final VBox messagesBox = new VBox(10);
    private final ScrollPane messagesScroll = new ScrollPane(messagesBox);
    private final VBox welcomeBox = new VBox(10);
    private final StackPane contentStack = new StackPane();
    private final TextArea inputArea = new TextArea();
    private final Button sendButton = new Button("↑");
    private final MenuButton plusButton = new MenuButton("+");
    private final Button newChatButton = new Button();
    private Label historyTitleLabel;
    private HBox thinkingRow;
    private final Label emptyTitleLabel = new Label();
    private final Label emptySubLabel = new Label();
    private MenuItem trainingCommandItem, dietCommandItem;
    private boolean busy;

    public AiChatPanel(TrainingPlan plan, Scene ownerScene) {
        this(plan, ownerScene, null);
    }

    public AiChatPanel(TrainingPlan plan, Scene ownerScene, AiAgentHandler agentHandler) {
        this.plan = plan;
        this.ownerScene = ownerScene;
        this.agentHandler = agentHandler;
    }

    /** 构建界面（放在训练分析页 AI 标签下）。 */
    public Node createView() {
        BorderPane root = new BorderPane();
        root.getStyleClass().add("ai-chat-root");
        root.setMinHeight(0);
        historyPane = (VBox) createHistoryPane();
        root.setLeft(historyPane);
        root.setCenter(createChatArea());

        List<AiChatStore.Conversation> conversations = AiChatStore.listConversations(plan.getName());
        if (conversations.isEmpty()) {
            startNewConversation();
        } else {
            loadConversation(conversations.get(0).id());
        }
        rebuildHistoryList();
        return root;
    }

    // ---------------- 左侧历史会话 ----------------

    private Node createHistoryPane() {
        VBox pane = new VBox(8);
        pane.getStyleClass().add("ai-history-pane");
        pane.setPrefWidth(220);
        pane.setMinWidth(200);

        newChatButton.setText(languageManager.getString("ai.chat.new"));
        newChatButton.getStyleClass().add("ai-new-chat");
        newChatButton.setMaxWidth(Double.MAX_VALUE);
        newChatButton.setOnAction(e -> startNewConversation());

        historyTitleLabel = new Label(languageManager.getString("ai.chat.history"));
        historyTitleLabel.getStyleClass().add("ai-history-title");

        historyScroll.setFitToWidth(true);
        historyScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        historyScroll.getStyleClass().add("ai-history-scroll");
        VBox.setVgrow(historyScroll, Priority.ALWAYS);

        pane.getChildren().addAll(newChatButton, historyTitleLabel, historyScroll);
        return pane;
    }

    private void rebuildHistoryList() {
        historyList.getChildren().clear();
        List<AiChatStore.Conversation> conversations = AiChatStore.listConversations(plan.getName());
        if (conversations.isEmpty()) {
            Label empty = new Label(languageManager.getString("ai.chat.history.empty"));
            empty.getStyleClass().add("ai-history-empty");
            historyList.getChildren().add(empty);
            return;
        }
        LocalDate today = LocalDate.now();
        String currentGroup = null;
        for (AiChatStore.Conversation conversation : conversations) {
            String group = groupFor(conversation.updatedAt().toLocalDate(), today);
            if (!group.equals(currentGroup)) {
                currentGroup = group;
                Label groupLabel = new Label(languageManager.getString("ai.chat.group." + group));
                groupLabel.getStyleClass().add("ai-history-group");
                historyList.getChildren().add(groupLabel);
            }
            Button item = new Button(conversation.title().isBlank()
                    ? languageManager.getString("ai.chat.untitled") : conversation.title());
            item.getStyleClass().add("ai-history-item");
            item.setMaxWidth(Double.MAX_VALUE);
            item.setAlignment(Pos.CENTER_LEFT);
            item.setUserData(conversation.id());
            item.setTooltip(new javafx.scene.control.Tooltip(conversation.title()));
            item.setOnAction(e -> loadConversation(conversation.id()));
            if (conversation.id().equals(conversationId)) {
                item.getStyleClass().add("ai-history-item-active");
            }
            MenuItem renameItem = new MenuItem(languageManager.getString("ai.chat.rename"));
            renameItem.setOnAction(e -> renameConversation(conversation.id(), conversation.title()));
            MenuItem deleteItem = new MenuItem(languageManager.getString("ai.chat.delete"));
            deleteItem.setOnAction(e -> deleteConversation(conversation.id(), conversation.title()));
            MenuButton moreButton = new MenuButton("⋯", null, renameItem, deleteItem);
            moreButton.getStyleClass().add("ai-history-more");
            HBox.setHgrow(item, Priority.ALWAYS);
            HBox row = new HBox(4, item, moreButton);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setMaxWidth(Double.MAX_VALUE);
            historyList.getChildren().add(row);
        }
    }

    private void updateActiveHistoryItems() {
        for (javafx.scene.Node node : historyList.getChildren()) {
            if (node instanceof HBox row) {
                for (javafx.scene.Node child : row.getChildren()) {
                    if (child instanceof Button button) {
                        button.getStyleClass().remove("ai-history-item-active");
                        if (conversationId != null && conversationId.equals(button.getUserData())) {
                            button.getStyleClass().add("ai-history-item-active");
                        }
                    }
                }
            }
        }
    }

    private void renameConversation(String id, String currentTitle) {
        javafx.scene.control.TextInputDialog dialog = new javafx.scene.control.TextInputDialog(
                currentTitle == null ? "" : currentTitle);
        dialog.setTitle(languageManager.getString("ai.chat.rename.header"));
        dialog.setHeaderText(languageManager.getString("ai.chat.rename.prompt"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        dialog.showAndWait().ifPresent(title -> {
            if (title != null && !title.isBlank()) {
                AiChatStore.renameConversation(plan.getName(), id, title.trim());
                rebuildHistoryList();
            }
        });
    }

    private void deleteConversation(String id, String title) {
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(
                javafx.scene.control.Alert.AlertType.CONFIRMATION);
        alert.setTitle(languageManager.getString("ai.chat.delete"));
        alert.setHeaderText(null);
        alert.setContentText(java.text.MessageFormat.format(
                languageManager.getString("ai.chat.delete.confirm"),
                title == null ? languageManager.getString("ai.chat.untitled") : title));
        StyleSupport.applyAlertStyles(alert, ownerScene);
        alert.showAndWait().ifPresent(button -> {
            if (button.getButtonData() == javafx.scene.control.ButtonBar.ButtonData.OK_DONE) {
                AiChatStore.deleteConversation(plan.getName(), id);
                if (id.equals(conversationId)) {
                    startNewConversation();
                }
                rebuildHistoryList();
            }
        });
    }


    private String groupFor(LocalDate date, LocalDate today) {
        long days = java.time.temporal.ChronoUnit.DAYS.between(date, today);
        if (days <= 0) {
            return "today";
        }
        if (days == 1) {
            return "yesterday";
        }
        if (days <= 7) {
            return "week";
        }
        if (days <= 30) {
            return "month";
        }
        return "older";
    }

    private void loadConversation(String id) {
        conversationId = id;
        history.clear();
        history.addAll(AiChatStore.loadConversation(plan.getName(), id));
        undoActions.clear();
        updateUndoButton();
        renderMessages();
        updateActiveHistoryItems();
        finishSending();
    }

    private void startNewConversation() {
        conversationId = null;
        history.clear();
        undoActions.clear();
        updateUndoButton();
        renderMessages();
        inputArea.clear();
        updateActiveHistoryItems();
        finishSending();
    }

    // ---------------- 右侧聊天区 ----------------

    private Node createChatArea() {
        VBox chatArea = new VBox(10);
        chatArea.getStyleClass().add("ai-chat-main");
        chatArea.setMinHeight(0);

        emptyTitleLabel.getStyleClass().add("ai-welcome-title");
        emptySubLabel.getStyleClass().add("ai-welcome-sub");
        emptySubLabel.setWrapText(true);
        emptySubLabel.setMaxWidth(520);
        emptySubLabel.setAlignment(Pos.CENTER);
        welcomeBox.setAlignment(Pos.CENTER);
        welcomeBox.getChildren().addAll(emptyTitleLabel, emptySubLabel);

        messagesBox.setPadding(new Insets(10, 20, 10, 20));
        messagesScroll.setFitToWidth(true);
        messagesScroll.setVisible(false);
        messagesScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        messagesScroll.getStyleClass().add("ai-messages-scroll");
        messagesScroll.setMinHeight(0);
        VBox.setVgrow(messagesScroll, Priority.ALWAYS);
        messagesScroll.setMaxWidth(Double.MAX_VALUE);

        contentStack.getChildren().addAll(welcomeBox, messagesScroll);
        VBox.setVgrow(contentStack, Priority.ALWAYS);
        contentStack.setAlignment(Pos.CENTER);
        contentStack.setMinHeight(0);

        Node inputCard = createInputCard();
        HBox inputWrapper = new HBox(inputCard);
        inputWrapper.setAlignment(Pos.CENTER);
        HBox.setHgrow(inputCard, Priority.ALWAYS);

        sidebarToggleButton = new Button("≡");
        sidebarToggleButton.getStyleClass().add("ai-sidebar-toggle");
        sidebarToggleButton.setFocusTraversable(false);
        sidebarToggleButton.setOnAction(e -> toggleHistory());
        updateSidebarTooltip();
        undoButton = new Button(languageManager.getString("ai.chat.undo"));
        undoButton.getStyleClass().add("ai-undo-button");
        undoButton.setVisible(false);
        undoButton.setManaged(false);
        undoButton.setOnAction(e -> undoLastActions());
        HBox topBar = new HBox(8, sidebarToggleButton, undoButton);
        topBar.setAlignment(Pos.CENTER_LEFT);

        attachmentLabel = new Label();
        attachmentLabel.getStyleClass().add("ai-attachment-label");
        Button removeAttachment = new Button("×");
        removeAttachment.getStyleClass().add("ai-attachment-remove");
        removeAttachment.setFocusTraversable(false);
        removeAttachment.setOnAction(e -> clearAttachments());
        attachmentBox = new HBox(8, attachmentLabel, removeAttachment);
        attachmentBox.getStyleClass().add("ai-attachment-row");
        attachmentBox.setAlignment(Pos.CENTER_LEFT);
        attachmentBox.setVisible(false);
        attachmentBox.setManaged(false);

        chatArea.getChildren().addAll(topBar, contentStack, attachmentBox, inputWrapper);
        return chatArea;
    }

    private Node createInputCard() {
        plusButton.getStyleClass().addAll("ai-plus-button");
        plusButton.setTooltip(new javafx.scene.control.Tooltip(
                languageManager.getString("ai.chat.plus.tooltip")));
        plusButton.setFocusTraversable(false);
        trainingCommandItem = new MenuItem(languageManager.getString("ai.chat.command.training"));
        trainingCommandItem.setOnAction(e -> send(languageManager.getString("ai.chat.command.training")));
        dietCommandItem = new MenuItem(languageManager.getString("ai.chat.command.diet"));
        dietCommandItem.setOnAction(e -> send(languageManager.getString("ai.chat.command.diet")));
        imageCommandItem = new MenuItem(languageManager.getString("ai.chat.command.image"));
        imageCommandItem.setOnAction(e -> chooseImage());
        MenuItem planReference = new MenuItem(languageManager.getString("ai.chat.reference.plan"));
        planReference.setOnAction(e -> attachReference("plan"));
        MenuItem recordsReference = new MenuItem(languageManager.getString("ai.chat.reference.records"));
        recordsReference.setOnAction(e -> attachReference("records"));
        MenuItem dietReference = new MenuItem(languageManager.getString("ai.chat.reference.diet"));
        dietReference.setOnAction(e -> attachReference("diet"));
        MenuItem mealPlanReference = new MenuItem(languageManager.getString("ai.chat.reference.mealplan"));
        mealPlanReference.setOnAction(e -> attachReference("mealplan"));
        plusButton.getItems().addAll(trainingCommandItem, dietCommandItem, imageCommandItem,
                planReference, recordsReference, dietReference, mealPlanReference);
        plusButton.showingProperty().addListener((obs, oldShowing, showing) -> {
            if (showing) {
                StyleSupport.transparentOpenContextMenus();
            }
        });

        inputArea.setPromptText(languageManager.getString("ai.chat.placeholder"));
        inputArea.setWrapText(true);
        inputArea.setPrefRowCount(2);
        inputArea.getStyleClass().add("ai-input-area");
        inputArea.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ENTER && !event.isShiftDown()) {
                event.consume();
                send(inputArea.getText());
            }
        });
        HBox.setHgrow(inputArea, Priority.ALWAYS);

        sendButton.getStyleClass().add("ai-send-button");
        sendButton.setFocusTraversable(false);
        sendButton.setOnAction(e -> send(inputArea.getText()));

        HBox card = new HBox(8, plusButton, inputArea, sendButton);
        card.getStyleClass().add("ai-input-card");
        card.setAlignment(Pos.CENTER_LEFT);
        card.setMaxWidth(800);
        HBox.setHgrow(inputArea, Priority.ALWAYS);
        return card;
    }

    // ---------------- 发送与渲染 ----------------

    private void send(String text) {
        boolean hasReference = pendingReference != null && !pendingReference.isBlank();
        if (busy || (pendingImage == null && !hasReference && (text == null || text.isBlank()))) {
            return;
        }
        String trimmed = text == null ? "" : text.trim();
        final String userText = trimmed.isEmpty()
                ? languageManager.getString(pendingImage != null
                        ? "ai.chat.image.default.prompt" : "ai.chat.reference.default.prompt")
                : trimmed;
        final File image = pendingImage;
        final String reference = pendingReference;
        clearAttachments();
        if (conversationId == null) {
            conversationId = AiChatStore.newConversationId();
        }
        busy = true;
        sendButton.setDisable(true);
        inputArea.clear();

        history.add(new AiChatStore.Message("user", userText));
        AiChatStore.saveConversation(plan.getName(), conversationId, history);
        renderMessages();
        rebuildHistoryList();

        if (!AiAnalysisService.isConfigured()) {
            appendAssistant(languageManager.getString("ai.chat.not.configured"));
            finishSending();
            return;
        }
        showThinking();

        List<AiChatStore.Message> snapshot = new ArrayList<>(history);
        String id = conversationId;
        Task<String> task = new Task<>() {
            @Override
            protected String call() {
                String promptForAi = reference == null || reference.isBlank() ? userText
                        : "[应用内引用]\n" + reference + "\n\n" + userText;
                return new AiChatService().chat(plan, snapshot, promptForAi, image);
            }
        };
        task.setOnSucceeded(event -> {
            AiAgentParser.ParsedReply parsed = AiAgentParser.parse(task.getValue());
            String display = parsed.text().isBlank()
                    ? languageManager.getString("ai.chat.agent.default.reply") : parsed.text();
            List<String> results = new ArrayList<>();
            undoActions.clear();
            if (parsed.hasActions() && agentHandler != null) {
                if (!confirmActions(parsed.actions())) {
                    persistAssistant(id, display + "\n\n" + languageManager.getString("ai.chat.actions.cancelled"));
                    finishSending();
                    return;
                }
                for (AiAgentParser.Action action : parsed.actions()) {
                    try {
                        if ("create_week_plan".equals(action.type()) && isDietRequest(userText)) {
                            results.add("• " + languageManager.getString("ai.chat.agent.diet.no.plan"));
                            continue;
                        }
                        String result = executeAction(action, undoActions);
                        if (result != null && !result.isBlank()) {
                            results.add("• " + result);
                        }
                    } catch (RuntimeException ex) {
                        results.add("• " + languageManager.getString("ai.chat.agent.failed") + " " + ex.getMessage());
                    }
                }
            } else if (!parsed.hasActions() && agentHandler != null && isPlanOpenRequest(userText)) {
                try {
                    results.add("• " + agentHandler.openFeature("plan"));
                } catch (RuntimeException ex) {
                    results.add("• " + languageManager.getString("ai.chat.agent.failed") + " " + ex.getMessage());
                }
            } else if (!parsed.hasActions() && agentHandler != null && isPlanRequest(userText)) {
                // 模型未输出动作块时，对“安排训练计划”做本地兜底，保证指令一定被执行
                try {
                    results.add("• " + createPlanFallback(userText));
                } catch (RuntimeException ex) {
                    results.add("• " + languageManager.getString("ai.chat.agent.failed") + " " + ex.getMessage());
                }
            }
            persistAssistant(id, results.isEmpty() ? display : display + "\n\n" + String.join("\n", results));
            updateUndoButton();
            finishSending();
        });
        task.setOnFailed(event -> {
            Throwable error = task.getException();
            if (error != null) {
                util.AppLog.error("AI 对话请求失败", error);
            }
            String detail = "";
            if (error != null) {
                detail = error.getMessage();
                if (detail == null || detail.isBlank()) {
                    detail = error.getClass().getSimpleName();
                }
            }
            if (detail == null || detail.isBlank()) {
                detail = languageManager.getString("ai.chat.error.unknown");
            }
            persistAssistant(id, languageManager.getString("ai.chat.error.prefix") + " " + detail);
            finishSending();
        });
        Thread thread = new Thread(task, "fitness-analyzer-ai-chat");
        thread.setDaemon(true);
        thread.start();
    }

    private void appendAssistant(String text) {
        history.add(new AiChatStore.Message("assistant", text));
        if (conversationId != null) {
            AiChatStore.saveConversation(plan.getName(), conversationId, history);
        }
        renderMessages();
    }

    private void renderMessages() {
        boolean empty = history.isEmpty();
        welcomeBox.setVisible(empty);
        welcomeBox.setManaged(empty);
        messagesScroll.setVisible(!empty);
        messagesScroll.setManaged(!empty);
        messagesBox.getChildren().clear();
        thinkingRow = null;
        for (int i = 0; i < history.size(); i++) {
            AiChatStore.Message message = history.get(i);
            addBubble(message.role(), message.content(), i);
        }
        if (!empty) {
            scrollToBottom();
        }
        updateWelcomeTexts();
    }

    private void addBubble(String role, String content, int messageIndex) {
        boolean user = "user".equals(role);
        Node bubble;
        if (user) {
            Label label = new Label(content == null ? "" : content);
            label.setWrapText(true);
            label.setMaxWidth(640);
            bubble = label;
        } else {
            bubble = MarkdownTextFlow.create(content);
        }
        bubble.getStyleClass().addAll("chat-bubble", user ? "chat-bubble-user" : "chat-bubble-ai");
        if (bubble instanceof javafx.scene.layout.Region region) {
            region.setMaxWidth(620);
        }
        HBox row = new HBox(bubble);
        row.setAlignment(user ? Pos.CENTER_RIGHT : Pos.CENTER_LEFT);
        row.setMaxWidth(Double.MAX_VALUE);
        javafx.scene.control.ContextMenu menu = new javafx.scene.control.ContextMenu();
        MenuItem copy = new MenuItem(languageManager.getString("ai.chat.message.copy"));
        copy.setOnAction(e -> copyMessage(content));
        MenuItem delete = new MenuItem(languageManager.getString("ai.chat.message.delete"));
        delete.setOnAction(e -> deleteMessage(messageIndex));
        menu.getItems().addAll(copy, delete);
        row.setOnContextMenuRequested(event ->
                menu.show(row, event.getScreenX(), event.getScreenY()));
        messagesBox.getChildren().add(row);
    }

    private void copyMessage(String content) {
        javafx.scene.input.Clipboard clipboard = javafx.scene.input.Clipboard.getSystemClipboard();
        javafx.scene.input.ClipboardContent clipboardContent = new javafx.scene.input.ClipboardContent();
        clipboardContent.putString(content == null ? "" : content);
        clipboard.setContent(clipboardContent);
    }

    private void deleteMessage(int index) {
        if (index < 0 || index >= history.size()) {
            return;
        }
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(
                javafx.scene.control.Alert.AlertType.CONFIRMATION);
        alert.setTitle(languageManager.getString("ai.chat.message.delete"));
        alert.setHeaderText(null);
        alert.setContentText(languageManager.getString("ai.chat.message.delete.confirm"));
        StyleSupport.applyAlertStyles(alert, ownerScene);
        alert.showAndWait().ifPresent(button -> {
            if (button.getButtonData() == javafx.scene.control.ButtonBar.ButtonData.OK_DONE) {
                history.remove(index);
                if (conversationId != null) {
                    if (history.isEmpty()) {
                        AiChatStore.deleteConversation(plan.getName(), conversationId);
                        startNewConversation();
                    } else {
                        AiChatStore.saveConversation(plan.getName(), conversationId, history);
                        renderMessages();
                    }
                } else {
                    renderMessages();
                }
                rebuildHistoryList();
            }
        });
    }

    private void chooseImage() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(languageManager.getString("ai.chat.image.choose"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(
                languageManager.getString("file.filter.images"), "*.png", "*.jpg", "*.jpeg", "*.webp", "*.bmp"));
        javafx.stage.Window window = plusButton.getScene() == null ? null : plusButton.getScene().getWindow();
        File file = chooser.showOpenDialog(window);
        if (file != null) {
            setPendingImage(file);
        }
    }

    private void setPendingImage(File file) {
        pendingImage = file;
        updateAttachmentBox();
    }

    private void setPendingReference(String label, String content) {
        pendingReferenceLabel = label;
        pendingReference = content == null ? "" : content;
        updateAttachmentBox();
    }

    private void clearAttachments() {
        pendingImage = null;
        pendingReference = null;
        pendingReferenceLabel = null;
        updateAttachmentBox();
    }

    private void updateAttachmentBox() {
        if (attachmentBox == null) {
            return;
        }
        boolean has = pendingImage != null || (pendingReference != null && !pendingReference.isBlank());
        attachmentBox.setVisible(has);
        attachmentBox.setManaged(has);
        if (!has) {
            return;
        }
        if (pendingImage != null) {
            attachmentLabel.setText(String.format(languageManager.getString("ai.chat.image.selected"),
                    pendingImage.getName()));
        } else {
            attachmentLabel.setText(String.format(languageManager.getString("ai.chat.reference.selected"),
                    pendingReferenceLabel == null ? "" : pendingReferenceLabel));
        }
    }

    private record ReferenceItem(String label, String content) {
        @Override
        public String toString() {
            return label;
        }
    }

    private void attachReference(String type) {
        java.util.List<ReferenceItem> items = new java.util.ArrayList<>();
        try {
            switch (type) {
                case "plan" -> {
                    StringBuilder sb = new StringBuilder();
                    if (plan.getExercises() != null) {
                        for (model.Exercise exercise : plan.getExercises()) {
                            sb.append("- ").append(exercise.getName()).append("\n");
                        }
                    }
                    items.add(new ReferenceItem(
                            languageManager.getString("ai.chat.reference.plan") + " · " + plan.getName(),
                            "训练计划：" + plan.getName() + "\n" + sb));
                }
                case "records" -> {
                    java.util.List<model.TrainingSession> sessions = new java.util.ArrayList<>(plan.getSessions());
                    sessions.removeIf(session -> session == null || session.isEmpty());
                    sessions.sort((a, b) -> b.getDate().compareTo(a.getDate()));
                    for (model.TrainingSession session : sessions) {
                        StringBuilder detail = new StringBuilder();
                        for (model.TrainingRecord record : session.getRecords()) {
                            detail.append("- ").append(record.getExercise().getName())
                                    .append("  ").append(record.getSets().size()).append(" 组")
                                    .append("  RPE ").append(String.format("%.1f", record.getRpe()))
                                    .append("\n");
                        }
                        items.add(new ReferenceItem(util.DateFormats.display(session.getDate())
                                + " · " + session.getRecords().size() + " 个动作",
                                "训练日期：" + session.getDate() + "\n" + detail));
                    }
                }
                case "diet" -> {
                    var entries = new storage.DietStorage().entriesBetween(
                            java.time.LocalDate.now().minusDays(30), java.time.LocalDate.now());
                    java.util.List<model.DietEntry> sorted = new java.util.ArrayList<>(entries);
                    sorted.sort((a, b) -> b.date().compareTo(a.date()));
                    for (model.DietEntry entry : sorted) {
                        String meal = entry.meal() == null || entry.meal().isBlank() ? "" : entry.meal() + " ";
                        items.add(new ReferenceItem(util.DateFormats.display(entry.date()) + " · "
                                + meal + entry.name() + " · " + Math.round(entry.calories()) + " kcal",
                                "饮食记录：" + entry.date() + " " + meal + entry.name()
                                        + "，热量 " + Math.round(entry.calories()) + " kcal"
                                        + "，P " + Math.round(entry.protein())
                                        + " C " + Math.round(entry.carbs())
                                        + " F " + Math.round(entry.fat())));
                    }
                }
                case "mealplan" -> {
                    for (service.DietPlanStore.PlannedMeal meal : service.DietPlanStore.all()) {
                        items.add(new ReferenceItem(util.DateFormats.display(meal.date()) + " · "
                                + meal.meal() + " · " + meal.food(),
                                "饮食安排：" + meal.date() + " " + meal.meal() + " " + meal.food()
                                        + "，热量 " + Math.round(meal.calories()) + " kcal"));
                    }
                }
                default -> {
                    return;
                }
            }
        } catch (RuntimeException ex) {
            showReferenceError(ex);
            return;
        }
        if (items.isEmpty()) {
            javafx.scene.control.Alert alert = new javafx.scene.control.Alert(
                    javafx.scene.control.Alert.AlertType.INFORMATION);
            alert.setTitle(languageManager.getString("alert.title.info"));
            alert.setHeaderText(null);
            alert.setContentText(languageManager.getString("ai.chat.reference.empty"));
            StyleSupport.applyAlertStyles(alert, ownerScene);
            alert.showAndWait();
            return;
        }

        javafx.scene.control.ListView<ReferenceItem> list = new javafx.scene.control.ListView<>(
                javafx.collections.FXCollections.observableArrayList(items));
        list.getSelectionModel().setSelectionMode(javafx.scene.control.SelectionMode.MULTIPLE);
        list.setPrefHeight(320);
        list.setCellFactory(view -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(ReferenceItem item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.label());
            }
        });

        Label hint = new Label(languageManager.getString("ai.chat.reference.select.hint"));
        hint.getStyleClass().add("label-info");
        hint.setWrapText(true);
        VBox content = new VBox(8, hint, list);
        content.setPadding(new javafx.geometry.Insets(12));

        javafx.scene.control.Dialog<java.util.List<ReferenceItem>> dialog = new javafx.scene.control.Dialog<>();
        dialog.setTitle(languageManager.getString("ai.chat.reference.select.title"));
        dialog.setHeaderText(null);
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        javafx.scene.control.ButtonType add = new javafx.scene.control.ButtonType(
                languageManager.getString("button.ok"),
                javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        javafx.scene.control.ButtonType cancel = new javafx.scene.control.ButtonType(
                languageManager.getString("button.cancel"),
                javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(add, cancel);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().setPrefWidth(620);
        dialog.setResultConverter(button -> button == add
                ? new java.util.ArrayList<>(list.getSelectionModel().getSelectedItems()) : null);
        dialog.showAndWait().ifPresent(selected -> {
            if (selected.isEmpty()) {
                return;
            }
            StringBuilder reference = new StringBuilder();
            for (ReferenceItem item : selected) {
                if (reference.length() > 0) {
                    reference.append("\n\n---\n\n");
                }
                reference.append(item.content());
            }
            setPendingReference(java.text.MessageFormat.format(
                    languageManager.getString("ai.chat.reference.selected.multi"), selected.size()),
                    reference.toString());
        });
    }

    private void showReferenceError(RuntimeException ex) {
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(
                javafx.scene.control.Alert.AlertType.WARNING);
        alert.setTitle(languageManager.getString("alert.title.warning"));
        alert.setHeaderText(null);
        alert.setContentText(ex.getMessage() == null ? "" : ex.getMessage());
        StyleSupport.applyAlertStyles(alert, ownerScene);
        alert.showAndWait();
    }

    private boolean isDietRequest(String text) {
        if (text == null) {
            return false;
        }
        String lower = text.toLowerCase();
        return text.contains("饮食") || text.contains("食谱") || text.contains("餐")
                || text.contains("营养") || lower.contains("diet") || lower.contains("meal");
    }

    private boolean isPlanOpenRequest(String text) {
        if (text == null) {
            return false;
        }
        boolean plan = text.contains("计划") || text.toLowerCase().contains("plan");
        boolean open = text.contains("打开") || text.contains("查看") || text.contains("看看")
                || text.contains("给我看") || text.toLowerCase().contains("open")
                || text.toLowerCase().contains("show");
        return plan && open;
    }

    private boolean isPlanRequest(String text) {
        if (text == null) {
            return false;
        }
        if (isDietRequest(text)) {
            return false;
        }
        boolean plan = text.contains("训练计划") || text.toLowerCase().contains("training plan");
        boolean create = text.contains("安排") || text.contains("创建") || text.contains("制定")
                || text.contains("生成") || text.toLowerCase().contains("create");
        return plan && create;
    }

    private String createPlanFallback(String text) {
        String lower = text == null ? "" : text.toLowerCase();
        String goal = "MUSCLE_GAIN";
        if (text != null && (text.contains("减脂") || text.contains("减肥"))) {
            goal = "FAT_LOSS";
        } else if (text != null && (text.contains("力量"))) {
            goal = "STRENGTH";
        }
        int days = 3;
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(\\d+)\\s*(天|days?|次/周|练)").matcher(lower);
        if (matcher.find()) {
            days = Integer.parseInt(matcher.group(1));
        }
        String experience = text != null && (text.contains("新手") || text.contains("初学")
                || text.contains("入门")) ? "BEGINNER" : "INTERMEDIATE";
        java.time.LocalDate start = text != null && text.contains("今天")
                ? LocalDate.now() : LocalDate.now().plusDays(1);
        return agentHandler.createWeekPlan(goal, days, experience, start, List.of());
    }

    /** 执行模型给出的一个动作，返回展示给用户的执行结果。 */
    private String executeAction(AiAgentParser.Action action, java.util.List<Runnable> undos) {
        Map<String, Object> data = action.data();
        return switch (action.type()) {
            case "create_week_plan" -> {
                java.util.List<service.PlannedWorkoutStore.PlannedWorkout> previous =
                        service.PlannedWorkoutStore.load(plan);
                String message = agentHandler.createWeekPlan(
                        AiAgentParser.text(data, "goal"),
                        (int) Math.round(AiAgentParser.number(data, "days", 3)),
                        AiAgentParser.text(data, "experience"),
                        parseOptionalDate(AiAgentParser.text(data, "start_date")),
                        AiAgentParser.parsePlan(data));
                undos.add(() -> service.PlannedWorkoutStore.save(plan.getName(), previous));
                yield message;
            }
            case "plan_diet" -> {
                java.time.LocalDate date = parseDate(AiAgentParser.text(data, "date"));
                String food = AiAgentParser.text(data, "food");
                java.util.Set<Long> beforePlanIds = new java.util.HashSet<>();
                for (DietPlanStore.PlannedMeal meal : DietPlanStore.entriesBetween(date, date)) {
                    beforePlanIds.add(meal.id());
                }
                String message = agentHandler.planDiet(date, AiAgentParser.text(data, "meal"), food,
                        AiAgentParser.number(data, "calories", 0),
                        AiAgentParser.number(data, "protein", 0),
                        AiAgentParser.number(data, "carbs", 0),
                        AiAgentParser.number(data, "fat", 0));
                for (DietPlanStore.PlannedMeal meal : DietPlanStore.entriesBetween(date, date)) {
                    if (!beforePlanIds.contains(meal.id())) {
                        long createdId = meal.id();
                        undos.add(() -> DietPlanStore.delete(createdId));
                        break;
                    }
                }
                yield message;
            }
            case "record_diet" -> {
                java.time.LocalDate date = parseDate(AiAgentParser.text(data, "date"));
                String food = AiAgentParser.text(data, "food");
                java.util.Set<Long> beforeDietIds = new java.util.HashSet<>();
                for (model.DietEntry entry : new DietStorage().entriesOn(date)) {
                    beforeDietIds.add(entry.id());
                }
                String message = agentHandler.recordDiet(date, food,
                        AiAgentParser.number(data, "calories", 0),
                        AiAgentParser.number(data, "protein", 0),
                        AiAgentParser.number(data, "carbs", 0),
                        AiAgentParser.number(data, "fat", 0));
                for (model.DietEntry entry : new DietStorage().entriesOn(date)) {
                    if (!beforeDietIds.contains(entry.id())) {
                        long createdId = entry.id();
                        undos.add(() -> new DietStorage().deleteEntry(createdId));
                        break;
                    }
                }
                yield message;
            }
            case "record_training" -> {
                List<TrainingSet> sets = new ArrayList<>();
                for (Object item : util.SimpleJson.asArray(data.get("sets"))) {
                    Map<String, Object> set = util.SimpleJson.asObject(item);
                    sets.add(new TrainingSet(
                            util.SimpleJson.number(set, "weight", 0),
                            (int) Math.round(util.SimpleJson.number(set, "reps", 0))));
                }
                java.time.LocalDate date = parseDate(AiAgentParser.text(data, "date"));
                String exerciseName = AiAgentParser.text(data, "exercise");
                // 快照记录全部同日会话的身份：日期不是身份，记录可能落在任意一条会话上。
                java.util.Set<model.TrainingRecord> recordsBefore = java.util.Collections.newSetFromMap(
                        new java.util.IdentityHashMap<>());
                for (TrainingSession sessionBefore : plan.getSessionsByDate(date)) {
                    recordsBefore.addAll(sessionBefore.getRecords());
                }
                String message = agentHandler.recordTraining(date, exerciseName, sets,
                        AiAgentParser.number(data, "rpe", 8));
                // 执行后按身份集找到新记录及其所在会话；撤销闭包直接捕获该会话对象，
                // 不再按日期重新查找（同日可能并存多条不同来源会话）。
                searchSession:
                for (TrainingSession changedSession : plan.getSessionsByDate(date)) {
                    for (model.TrainingRecord createdRecord : changedSession.getRecords()) {
                        if (!recordsBefore.contains(createdRecord)) {
                            undos.add(() -> {
                                if (!changedSession.getRecords().contains(createdRecord)) {
                                    return;
                                }
                                changedSession.removeRecord(createdRecord);
                                if (changedSession.isEmpty()) {
                                    plan.removeSession(changedSession);
                                    new TrainingSessionStorage().deleteSession(plan, changedSession);
                                } else {
                                    new TrainingSessionStorage()
                                            .updateSessionByIdentity(plan, changedSession, changedSession);
                                }
                                agentHandler.refresh();
                            });
                            break searchSession;
                        }
                    }
                }
                yield message;
            }
            case "open_feature" -> agentHandler.openFeature(AiAgentParser.text(data, "feature"));
            default -> languageManager.getString("ai.chat.agent.unknown") + " " + action.type();
        };
    }

    private LocalDate parseOptionalDate(String value) {
        try {
            return value == null || value.isBlank() ? null : LocalDate.parse(value.trim());
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private LocalDate parseDate(String value) {
        try {
            return value == null || value.isBlank() ? LocalDate.now() : LocalDate.parse(value.trim());
        } catch (RuntimeException ex) {
            return LocalDate.now();
        }
    }

    /** 执行前确认：展示将执行的日期/食物/动作摘要。 */
    private boolean confirmActions(List<AiAgentParser.Action> actions) {
        if (actions.isEmpty()) {
            return true;
        }
        StringBuilder summary = new StringBuilder();
        for (AiAgentParser.Action action : actions) {
            String line = describeAction(action);
            if (line != null && !line.isBlank()) {
                summary.append("• ").append(line).append("\n");
            }
        }
        javafx.scene.control.Alert alert = new javafx.scene.control.Alert(
                javafx.scene.control.Alert.AlertType.CONFIRMATION);
        alert.setTitle(languageManager.getString("ai.chat.preview.title"));
        alert.setHeaderText(languageManager.getString("ai.chat.preview.header"));
        alert.setContentText(summary.toString().trim());
        if (undoButton != null && undoButton.getScene() != null) {
            StyleSupport.applyAlertStyles(alert, undoButton.getScene());
        }
        javafx.scene.control.ButtonType ok = new javafx.scene.control.ButtonType(
                languageManager.getString("ai.chat.preview.confirm"),
                javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        javafx.scene.control.ButtonType cancel = new javafx.scene.control.ButtonType(
                languageManager.getString("ai.chat.preview.cancel"),
                javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(ok, cancel);
        return alert.showAndWait().filter(ok::equals).isPresent();
    }

    private String describeAction(AiAgentParser.Action action) {
        Map<String, Object> data = action.data();
        return switch (action.type()) {
            case "create_week_plan" -> String.format(languageManager.getString("ai.chat.preview.plan"),
                    Math.round(AiAgentParser.number(data, "days", 3)),
                    AiAgentParser.text(data, "start_date"));
            case "record_diet" -> String.format(languageManager.getString("ai.chat.preview.diet"),
                    AiAgentParser.text(data, "date"), AiAgentParser.text(data, "food"),
                    Math.round(AiAgentParser.number(data, "calories", 0)));
            case "plan_diet" -> String.format(languageManager.getString("ai.chat.preview.plan.diet"),
                    AiAgentParser.text(data, "date"), AiAgentParser.text(data, "meal"),
                    AiAgentParser.text(data, "food"));
            case "record_training" -> String.format(languageManager.getString("ai.chat.preview.training"),
                    AiAgentParser.text(data, "date"), AiAgentParser.text(data, "exercise"));
            case "open_feature" -> String.format(languageManager.getString("ai.chat.preview.open"),
                    AiAgentParser.text(data, "feature"));
            default -> action.type();
        };
    }

    private void updateUndoButton() {
        if (undoButton == null) {
            return;
        }
        boolean has = !undoActions.isEmpty();
        undoButton.setVisible(has);
        undoButton.setManaged(has);
    }

    private void undoLastActions() {
        if (undoActions.isEmpty()) {
            return;
        }
        List<Runnable> copy = new ArrayList<>(undoActions);
        undoActions.clear();
        for (int i = copy.size() - 1; i >= 0; i--) {
            try {
                copy.get(i).run();
            } catch (RuntimeException ex) {
                util.AppLog.warn("撤销 AI 操作失败：" + ex.getMessage());
            }
        }
        agentHandler.refresh();
        updateUndoButton();
        appendAssistant(languageManager.getString("ai.chat.undo.done"));
    }

    /** 把 AI 回复写入它所属的会话；若用户已切换会话则只保存不刷新当前界面。 */
    private void persistAssistant(String id, String answer) {
        List<AiChatStore.Message> target = AiChatStore.loadConversation(plan.getName(), id);
        target.add(new AiChatStore.Message("assistant", answer));
        AiChatStore.saveConversation(plan.getName(), id, target);
        if (id != null && id.equals(conversationId)) {
            history.clear();
            history.addAll(target);
            renderMessages();
        }
        rebuildHistoryList();
    }

    private void showThinking() {
        hideThinking();
        Label label = new Label(languageManager.getString("ai.chat.thinking"));
        label.getStyleClass().addAll("chat-bubble", "chat-bubble-ai", "chat-thinking");
        thinkingRow = new HBox(label);
        thinkingRow.setAlignment(Pos.CENTER_LEFT);
        thinkingRow.setMaxWidth(Double.MAX_VALUE);
        messagesBox.getChildren().add(thinkingRow);
        scrollToBottom();
    }

    private void hideThinking() {
        if (thinkingRow != null) {
            messagesBox.getChildren().remove(thinkingRow);
            thinkingRow = null;
        }
    }

    private void finishSending() {
        busy = false;
        sendButton.setDisable(false);
        inputArea.requestFocus();
    }

    private void scrollToBottom() {
        Platform.runLater(() -> messagesScroll.setVvalue(1.0));
    }

    /** 收起/展开左侧历史会话栏。 */
    private void toggleHistory() {
        historyVisible = !historyVisible;
        if (historyPane != null) {
            historyPane.setVisible(historyVisible);
            historyPane.setManaged(historyVisible);
        }
        updateSidebarTooltip();
    }

    private void updateSidebarTooltip() {
        if (sidebarToggleButton == null) {
            return;
        }
        String key = historyVisible ? "ai.chat.history.collapse" : "ai.chat.history.expand";
        String text = languageManager.getString(key);
        sidebarToggleButton.setTooltip(new javafx.scene.control.Tooltip(text));
        sidebarToggleButton.setAccessibleText(text);
    }

    private void updateWelcomeTexts() {
        emptyTitleLabel.setText(languageManager.getString("ai.chat.empty.title"));
        emptySubLabel.setText(languageManager.getString("ai.chat.empty.sub"));
    }

    // ---------------- 语言切换 ----------------

    public void updateTexts() {
        newChatButton.setText(languageManager.getString("ai.chat.new"));
        if (historyTitleLabel != null) {
            historyTitleLabel.setText(languageManager.getString("ai.chat.history"));
        }
        if (undoButton != null) {
            undoButton.setText(languageManager.getString("ai.chat.undo"));
        }
        inputArea.setPromptText(languageManager.getString("ai.chat.placeholder"));
        plusButton.setTooltip(new javafx.scene.control.Tooltip(languageManager.getString("ai.chat.plus.tooltip")));
        if (trainingCommandItem != null) {
            trainingCommandItem.setText(languageManager.getString("ai.chat.command.training"));
            dietCommandItem.setText(languageManager.getString("ai.chat.command.diet"));
            imageCommandItem.setText(languageManager.getString("ai.chat.command.image"));
        }
        updateWelcomeTexts();
        updateSidebarTooltip();
        rebuildHistoryList();
    }
}
