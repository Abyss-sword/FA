package ui.content;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import util.LanguageManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 3.2.1 操作指南：目录 + 阅读正文 + 快捷键表。
 *
 * <p>正文来自本地化的 Markdown，经 {@link MarkdownContentParser} 转成 ContentDocument；
 * 目录由二级标题生成，点击滚动到对应位置。语言切换时整体重建。</p>
 */
public final class GuideContentView {

    private final LanguageManager language = LanguageManager.getInstance();
    private final VBox root = new VBox(0);
    private final VBox toc = new VBox(4);
    private final ScrollPane scroll = new ScrollPane();
    private final Map<String, Node> headings = new LinkedHashMap<>();

    public GuideContentView() {
        root.getStyleClass().add("guide-view");
        root.setPadding(new Insets(20));
        root.setSpacing(12);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.getStyleClass().add("guide-scroll");
        rebuild();
        language.currentLanguageProperty().addListener((obs, oldLanguage, newLanguage) ->
                Platform.runLater(this::rebuild));
    }

    /** 节点（自带内部滚动，由设置页直接放入 Tab）。 */
    public Node create() {
        return root;
    }

    private void rebuild() {
        headings.clear();
        toc.getChildren().clear();
        String markdown = language.getString("guide.content");
        ContentDocument parsed = MarkdownContentParser.parse(markdown, null);
        List<ContentDocument.Block> blocks = new ArrayList<>(parsed.blocks());
        blocks.add(new ContentDocument.Heading(2, language.getString("guide.shortcuts.title")));
        blocks.add(new ContentDocument.Table(
                List.of(language.getString("guide.shortcuts.action"),
                        language.getString("guide.shortcuts.keys")),
                shortcutRows(), 0));

        ContentDocument.Builder builder = ContentDocument.builder()
                .title(language.getString("guide.title"))
                .subtitle(language.getString("guide3.subtitle"));
        for (ContentDocument.Block block : blocks) {
            builder.add(block);
        }
        Node rendered = ContentRenderer.render(builder.build());

        Label tocTitle = new Label(language.getString("guide3.toc"));
        tocTitle.getStyleClass().add("guide-toc-title");
        toc.getStyleClass().add("guide-toc");
        toc.getChildren().add(tocTitle);

        if (rendered instanceof VBox contentBox) {
            for (Node node : contentBox.getChildren()) {
                if (node instanceof Label label && label.getStyleClass().contains("content-h2")) {
                    String text = label.getText();
                    headings.putIfAbsent(text, label);
                    Button item = new Button(text);
                    item.getStyleClass().add("guide-toc-item");
                    item.setMaxWidth(Double.MAX_VALUE);
                    item.setAlignment(Pos.CENTER_LEFT);
                    item.setWrapText(true);
                    item.setOnAction(event -> scrollTo(label, contentBox));
                    toc.getChildren().add(item);
                }
            }
            scroll.setContent(contentBox);
        } else {
            scroll.setContent(rendered);
        }

        VBox left = new VBox(8, toc);
        left.getStyleClass().add("guide-toc-pane");
        left.setMinWidth(150);
        left.setPrefWidth(176);
        left.setMaxWidth(200);
        HBox body = new HBox(18, left, scroll);
        HBox.setHgrow(scroll, Priority.ALWAYS);
        VBox.setVgrow(body, Priority.ALWAYS);
        root.getChildren().setAll(body);
    }

    private void scrollTo(Node node, VBox content) {
        double height = content.getHeight();
        if (height <= 0) {
            return;
        }
        double target = node.getBoundsInParent().getMinY();
        scroll.setVvalue(Math.max(0, Math.min(1, target / height)));
    }

    private List<List<String>> shortcutRows() {
        return List.of(
                List.of(language.getString("guide.shortcuts.pages"), "Ctrl + 1..5"),
                List.of(language.getString("guide.shortcuts.record"), "Ctrl + N"),
                List.of(language.getString("guide.shortcuts.refresh"), "Ctrl + R / F5"),
                List.of(language.getString("guide.shortcuts.filter"), "Ctrl + F"));
    }
}
