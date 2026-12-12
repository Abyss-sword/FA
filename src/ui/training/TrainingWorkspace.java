package ui.training;

import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import service.PlannedWorkoutStore;
import ui.PageLayout;
import ui.components.PageHeader;
import ui.shell.Icons;
import ui.shell.SegmentedControl;
import util.LanguageManager;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/**
 * 训练工作空间（3.2）：计划与日程 / 历史记录 / 动作库 三区共用一套页头与子导航。
 *
 * <p>三区内部各自是主从布局（计划详情、记录详情、动作教学都在页内右侧展示），
 * 不再把高频详情放进模态弹窗。
 */
public final class TrainingWorkspace {

    private final LanguageManager language = LanguageManager.getInstance();
    private final TrainingPlan plan;
    private final SegmentedControl tabs;
    private final StackPane content = new StackPane();
    private final PageHeader header;
    private final Label subtitle = new Label();
    private final Node scheduleView;
    private final Node planView;
    private final Node recordView;
    private final Node libraryView;

    public TrainingWorkspace(TrainingPlan plan, Node scheduleView, Node planView, Node recordView, Node libraryView,
                             Runnable onRecordTraining, Runnable onGeneratePlan, Runnable onRefresh) {
        this.plan = plan;
        this.scheduleView = scheduleView;
        this.planView = planView;
        this.recordView = recordView;
        this.libraryView = libraryView;

        Button refresh = new Button(language.getString("training3.header.refresh"), Icons.of("refresh", 14));
        refresh.getStyleClass().addAll("modern-button", "button-quiet");
        refresh.setOnAction(e -> onRefresh.run());

        Button generator = new Button(language.getString("button.plan.generator"));
        generator.getStyleClass().addAll("modern-button", "button-secondary");
        generator.setOnAction(e -> onGeneratePlan.run());

        Button record = new Button(language.getString("training3.header.record"), Icons.of("plus", 16));
        record.getStyleClass().addAll("modern-button", "button-primary");
        record.setId("training-record-action");
        record.setOnAction(e -> onRecordTraining.run());

        header = new PageHeader("", null);
        header.setActions(refresh, generator, record);

        tabs = new SegmentedControl(
                new SegmentedControl.Item("schedule", "training4.tab.schedule"),
                new SegmentedControl.Item("plans", "training4.tab.plans"),
                new SegmentedControl.Item("records", "training3.tab.records"),
                new SegmentedControl.Item("library", "training3.tab.library"));
        tabs.setOnChange(this::showSection);
        tabs.setMaxWidth(Region.USE_PREF_SIZE);

        content.getChildren().addAll(scheduleView, planView, recordView, libraryView);
        content.setId("training-sections");
        for (Node node : content.getChildren()) {
            node.setVisible(false);
            node.setManaged(false);
        }
        VBox.setVgrow(content, Priority.ALWAYS);
        updateTexts();
        showSection("schedule");
    }

    /** 页面节点（由壳层承载）。 */
    public Node getView() {
        VBox page = new VBox(14);
        page.getStyleClass().add("training-workspace");
        page.setMaxWidth(PageLayout.WIDE_MAX_WIDTH);
        tabs.setMaxWidth(Region.USE_PREF_SIZE);
        page.getChildren().addAll(header, tabs, content);
        VBox.setVgrow(content, Priority.ALWAYS);
        ScrollPane scroll = PageLayout.scrollWide(page);
        return scroll;
    }

    /** 切换子区（plan/records/library），供导航与截图工具使用。 */
    public void showSection(String id) {
        String normalized = switch (id) {
            case "plan", "plans" -> "plans";
            case "schedule", "records", "library" -> id;
            default -> "schedule";
        };
        Node target = switch (normalized) {
            case "plans" -> planView;
            case "records" -> recordView;
            case "library" -> libraryView;
            default -> scheduleView;
        };
        for (Node node : content.getChildren()) {
            boolean active = node == target;
            node.setVisible(active);
            node.setManaged(active);
        }
        target.toFront();
        ui.motion.Motion.pageIn(target);
        // 避免 SegmentedControl 的回调再次调用 select 形成递归
        if (!normalized.equals(tabs.selectedId())) {
            tabs.select(normalized);
        }
        refreshSubtitle();
    }

    /** 当前子区 id。 */
    public String currentSection() {
        return tabs.selectedId() == null ? "schedule" : tabs.selectedId();
    }

    /** 数据变化后刷新页头统计。 */
    public void refresh() {
        refreshSubtitle();
    }

    private void refreshSubtitle() {
        int plans = 1;
        int sessions = 0;
        for (model.TrainingSession session : plan.getSessions()) {
            if (session != null && !session.isEmpty()) {
                sessions++;
            }
        }
        int weekPlanned = 0;
        LocalDate monday = LocalDate.now().with(DayOfWeek.MONDAY);
        List<PlannedWorkoutStore.PlannedWorkout> schedule = PlannedWorkoutStore.load(plan);
        for (PlannedWorkoutStore.PlannedWorkout workout : schedule) {
            if (workout != null && !workout.date().isBefore(monday) && !workout.date().isAfter(monday.plusDays(6))) {
                weekPlanned++;
            }
        }
        header.setSubtitle(java.text.MessageFormat.format(language.getString("training3.subtitle"),
                plans, weekPlanned, sessions, service.ExerciseCatalog.displayList(plan).size()));
    }

    /** 语言切换后刷新页头/子导航/文案。 */
    public void updateTexts() {
        header.setEyebrow(language.getString("tab.training"));
        header.setTitle(language.getString("training3.title"));
        tabs.updateTexts();
        refreshSubtitle();
    }
}
