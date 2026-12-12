package ui.coach;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import ui.PageLayout;
import ui.components.PageHeader;
import ui.shell.Icons;
import util.LanguageManager;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * AI 教练工作区（3.2）：左侧分区导航 + 右侧内容，替代嵌套 TabPane。
 *
 * <p>四个分区：概览（周报/营养/建议）、综合报告、深度分析、AI 教练。
 * 首次进入概览时由宿主触发默认报告/概览生成，避免“只有按钮和大片空白”。
 */
public final class CoachWorkspace {

    private final LanguageManager language = LanguageManager.getInstance();
    private final TrainingPlan plan;
    private final PageHeader header = new PageHeader("", null);
    private final VBox nav = new VBox(2);
    private final StackPane content = new StackPane();
    private final Map<String, Node> sections = new LinkedHashMap<>();
    private final Map<String, Button> navButtons = new LinkedHashMap<>();
    private Consumer<String> onSelect = id -> { };
    private String current = "overview";

    public CoachWorkspace(TrainingPlan plan, Node overview, Node report, Node deep, Node ai, Node adaptive) {
        this.plan = plan;
        sections.put("overview", overview);
        sections.put("report", report);
        sections.put("deep", deep);
        sections.put("ai", ai);
        sections.put("adaptive", adaptive);

        nav.getStyleClass().add("coach-nav");
        String[][] items = {
                {"overview", "analysis.tab.overview", "spark"},
                {"report", "analysis.tab.report", "log"},
                {"deep", "analysis.tab.deep", "progress"},
                {"ai", "analysis.tab.ai", "coach"},
                {"adaptive", "analysis.tab.adaptive", "settings"}
        };
        for (String[] item : items) {
            Button button = new Button(language.getString(item[1]));
            button.setGraphic(Icons.of(item[2], 16));
            button.setGraphicTextGap(10);
            button.getStyleClass().add("coach-nav-item");
            button.setMaxWidth(Double.MAX_VALUE);
            button.setAlignment(Pos.CENTER_LEFT);
            button.setId("coach-nav-" + item[0]);
            button.setOnAction(e -> select(item[0]));
            navButtons.put(item[0], button);
            nav.getChildren().add(button);
        }
        for (Node node : sections.values()) {
            node.setVisible(false);
            node.setManaged(false);
            content.getChildren().add(node);
        }
        HBox.setHgrow(content, Priority.ALWAYS);

        header.setActions();
        select("overview");
        updateTexts();
    }

    /** 页面节点（由壳层承载）；页头固定，内容区各自滚动。 */
    public Node getView() {
        HBox body = new HBox(16, nav, content);
        body.setAlignment(Pos.TOP_LEFT);
        body.setMaxHeight(Double.MAX_VALUE);
        HBox.setHgrow(content, Priority.ALWAYS);
        VBox page = new VBox(14, header, body);
        page.getStyleClass().add("coach-workspace");
        page.setMaxWidth(PageLayout.WIDE_MAX_WIDTH);
        page.setMaxHeight(Double.MAX_VALUE);
        VBox.setVgrow(body, Priority.ALWAYS);
        return page;
    }

    /** 切换分区；同一 id 也会触发回调（用于刷新）。 */
    public void select(String id) {
        Node target = sections.get(id);
        if (target == null) {
            return;
        }
        current = id;
        for (Map.Entry<String, Node> entry : sections.entrySet()) {
            boolean active = entry.getKey().equals(id);
            entry.getValue().setVisible(active);
            entry.getValue().setManaged(active);
        }
        target.toFront();
        for (Map.Entry<String, Button> entry : navButtons.entrySet()) {
            entry.getValue().getStyleClass().remove("coach-nav-item-active");
            if (entry.getKey().equals(id)) {
                entry.getValue().getStyleClass().add("coach-nav-item-active");
            }
        }
        onSelect.accept(id);
    }

    /** 当前分区 id。 */
    public String currentSection() {
        return current;
    }

    /** 分区切换回调（宿主用于按需生成报告/概览）。 */
    public void setOnSelect(Consumer<String> onSelect) {
        this.onSelect = onSelect == null ? id -> { } : onSelect;
    }

    /** 语言切换后刷新页头/导航；分区内部由各自 updateTexts 负责。 */
    public void updateTexts() {
        header.setEyebrow(language.getString("tab.coach"));
        header.setTitle(language.getString("coach3.title"));
        header.setSubtitle(java.text.MessageFormat.format(language.getString("coach3.subtitle"),
                plan.getSessions().size()));
        navButtons.get("overview").setText(language.getString("analysis.tab.overview"));
        navButtons.get("report").setText(language.getString("analysis.tab.report"));
        navButtons.get("deep").setText(language.getString("analysis.tab.deep"));
        navButtons.get("ai").setText(language.getString("analysis.tab.ai"));
        navButtons.get("adaptive").setText(language.getString("analysis.tab.adaptive"));
    }
}
