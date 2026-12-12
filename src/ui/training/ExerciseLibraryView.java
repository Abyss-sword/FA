package ui.training;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.TilePane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import model.Exercise;
import model.MuscleGroup;
import model.TrainingPlan;
import service.ExerciseCatalog;
import service.ExerciseGuideLibrary;
import javafx.scene.control.ScrollPane;
import ui.shell.DetailPane;
import ui.shell.Icons;
import util.LanguageManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * 动作库页（3.2）：左部位筛选、中动作卡、右教学详情。
 *
 * <p>动作库以前只能从「管理动作」弹窗进入，是典型的不可发现功能；现在作为训练工作空间的一区，
 * 支持搜索 + 部位过滤 + 教学正文预览。「管理动作」仍在右上角作为高级编辑入口。
 */
public final class ExerciseLibraryView {

    private static final int PAGE_SIZE = 24;
    private static final String ALL_EQUIPMENT = "__all__";

    private final LanguageManager language = LanguageManager.getInstance();
    private final TrainingPlan plan;
    private final Runnable onManageExercises;
    private final Supplier<javafx.scene.Scene> sceneSupplier;

    private final TextField searchField = new TextField();
    private final ComboBox<String> equipmentFilter = new ComboBox<>();
    private final Button prevPage = new Button();
    private final Button nextPage = new Button();
    private final Label pageLabel = new Label();
    private int currentPage;
    private List<Exercise> filteredCache = List.of();
    private final Button manageButton = new Button();
    private final VBox regionList = new VBox(4);
    private final TilePane grid = new TilePane(10, 10);
    private final DetailPane detail = new DetailPane();
    private final Label countLabel = new Label();
    private final ScrollPane guideScroll = new ScrollPane();

    private String selectedRegion = "all";

    public ExerciseLibraryView(TrainingPlan plan, Runnable onManageExercises,
                               Supplier<javafx.scene.Scene> sceneSupplier) {
        this.plan = plan;
        this.onManageExercises = onManageExercises;
        this.sceneSupplier = sceneSupplier;
        build();
        rebuildEquipmentFilter();
        refresh();
    }

    private void build() {
        searchField.setPromptText(language.getString("library3.search.prompt"));
        searchField.getStyleClass().add("text-field");
        searchField.textProperty().addListener((obs, oldValue, newValue) -> {
            currentPage = 0;
            refresh();
        });
        HBox.setHgrow(searchField, Priority.ALWAYS);

        manageButton.getStyleClass().addAll("modern-button", "button-secondary");
        manageButton.setOnAction(e -> onManageExercises.run());

        equipmentFilter.setMinWidth(132);
        equipmentFilter.setPrefWidth(156);
        equipmentFilter.valueProperty().addListener((obs, oldValue, newValue) -> {
            currentPage = 0;
            refresh();
        });
        HBox top = new HBox(10, Icons.of("search", 16), searchField, equipmentFilter, manageButton);
        top.setAlignment(Pos.CENTER_LEFT);

        regionList.getStyleClass().add("library-region-list");
        grid.getStyleClass().add("library-grid");

        grid.setTileAlignment(Pos.TOP_LEFT);
        grid.setPrefColumns(2);
        grid.setPrefTileWidth(200);
        ScrollPane gridScroll = new ScrollPane(grid);
        gridScroll.setFitToWidth(true);
        gridScroll.viewportBoundsProperty().addListener((obs, oldBounds, bounds) -> {
            if (bounds == null || bounds.getWidth() <= 0) {
                return;
            }
            int columns = Math.max(1, (int) ((bounds.getWidth() + 10) / 210.0));
            grid.setPrefColumns(columns);
            double tileWidth = Math.max(150, (bounds.getWidth() - (columns - 1) * 10 - 8) / columns);
            grid.setPrefTileWidth(tileWidth);
        });
        gridScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        gridScroll.getStyleClass().add("page-scroll");
        HBox.setHgrow(gridScroll, Priority.ALWAYS);

        guideScroll.setFitToWidth(true);
        guideScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        guideScroll.setPrefHeight(520);
        guideScroll.getStyleClass().add("page-scroll");
        detail.setPrefWidth(400);
        detail.setMinWidth(340);
        detail.showEmpty("library3.guide.empty.title", "library3.guide.empty.hint");
        detail.setOnClose(() -> detail.showEmpty("library3.guide.empty.title", "library3.guide.empty.hint"));

        countLabel.getStyleClass().add("v2-muted");
        Region pagerSpacer = new Region();
        HBox.setHgrow(pagerSpacer, Priority.ALWAYS);
        for (Button button : new Button[]{prevPage, nextPage}) {
            button.getStyleClass().addAll("modern-button", "button-quiet", "modern-button-xs");
            button.setMinWidth(Region.USE_PREF_SIZE);
        }
        prevPage.setOnAction(e -> {
            if (currentPage > 0) {
                currentPage--;
                refresh();
                gridScroll.setVvalue(0);
            }
        });
        nextPage.setOnAction(e -> {
            int pages = Math.max(1, (filteredCache.size() + PAGE_SIZE - 1) / PAGE_SIZE);
            if (currentPage + 1 < pages) {
                currentPage++;
                refresh();
                gridScroll.setVvalue(0);
            }
        });
        pageLabel.getStyleClass().add("v2-muted");
        HBox pager = new HBox(8, countLabel, pagerSpacer, prevPage, pageLabel, nextPage);
        pager.setAlignment(Pos.CENTER_LEFT);
        VBox middle = new VBox(8, pager, gridScroll);
        VBox.setVgrow(gridScroll, Priority.ALWAYS);

        HBox body = new HBox(14, regionList, middle, detail);
        body.setAlignment(Pos.TOP_LEFT);
        VBox.setVgrow(body, Priority.ALWAYS);

        root.getChildren().addAll(top, body);
        buildRegionList();
    }

    private final VBox root = new VBox(12);

    private void buildRegionList() {
        addRegion("all", language.getString("library3.region.all"), "spark");
        for (MuscleGroup group : new MuscleGroup[]{MuscleGroup.CHEST, MuscleGroup.BACK,
                MuscleGroup.LEGS, MuscleGroup.SHOULDERS, MuscleGroup.ARMS, MuscleGroup.CORE}) {
            addRegion(group.name().toLowerCase(Locale.ROOT), group.getDescription(), regionIcon(group));
        }
    }

    private String regionIcon(MuscleGroup group) {
        return switch (group) {
            case CHEST -> "training";
            case BACK -> "training";
            case LEGS -> "training";
            case SHOULDERS -> "training";
            case ARMS -> "training";
            default -> "coach";
        };
    }

    private void addRegion(String id, String text, String iconName) {
        Button button = new Button(text);
        button.getStyleClass().add("library-region");
        button.setMaxWidth(Double.MAX_VALUE);
        button.setAlignment(Pos.CENTER_LEFT);
        button.setOnAction(e -> {
            selectedRegion = id;
            refresh();
        });
        button.setUserData(id);
        regionList.getChildren().add(button);
    }

    /** 页面节点。 */
    public Node getView() {
        VBox page = root;
        page.setMaxWidth(ui.PageLayout.WIDE_MAX_WIDTH);
        return page;
    }

    /** 重建动作卡：部位/搜索/器械过滤 + 分页；每页 24 条。 */
    public void refresh() {
        for (Node child : regionList.getChildren()) {
            child.getStyleClass().remove("library-region-active");
            if (child.getUserData() != null && child.getUserData().equals(selectedRegion)) {
                child.getStyleClass().add("library-region-active");
            }
        }
        String keyword = searchField.getText() == null ? ""
                : searchField.getText().trim().toLowerCase(Locale.ROOT);
        String equipment = equipmentFilter.getValue();
        boolean allEquipment = equipment == null || ALL_EQUIPMENT.equals(equipment);
        List<Exercise> all = ExerciseCatalog.displayList(plan);
        List<Exercise> filtered = new ArrayList<>();
        for (Exercise exercise : all) {
            if (exercise == null || exercise.getName() == null) {
                continue;
            }
            if (!"all".equals(selectedRegion)) {
                MuscleGroup group = exercise.getMuscleGroup();
                if (group == null || !group.name().toLowerCase(Locale.ROOT).equals(selectedRegion)) {
                    continue;
                }
            }
            String rawEquipment = ExerciseCatalog.equipmentOf(exercise);
            if (!allEquipment && !rawEquipment.equals(equipment)) {
                continue;
            }
            if (!keyword.isEmpty()) {
                String name = exercise.getName().toLowerCase(Locale.ROOT);
                String equipmentLabel = equipmentLabel(rawEquipment).toLowerCase(Locale.ROOT);
                if (!name.contains(keyword) && !rawEquipment.toLowerCase(Locale.ROOT).contains(keyword)
                        && !equipmentLabel.contains(keyword)) {
                    continue;
                }
            }
            filtered.add(exercise);
        }
        filteredCache = filtered;
        int pages = Math.max(1, (filtered.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        currentPage = Math.max(0, Math.min(currentPage, pages - 1));
        int from = currentPage * PAGE_SIZE;
        int to = Math.min(filtered.size(), from + PAGE_SIZE);
        countLabel.setText(java.text.MessageFormat.format(language.getString("library4.count"),
                filtered.size()));
        pageLabel.setText(java.text.MessageFormat.format(language.getString("library4.page"),
                currentPage + 1, pages));
        prevPage.setDisable(currentPage <= 0);
        nextPage.setDisable(currentPage >= pages - 1);
        grid.getChildren().clear();
        for (int i = from; i < to; i++) {
            grid.getChildren().add(card(filtered.get(i)));
        }
        if (filtered.isEmpty()) {
            Label empty = new Label(language.getString("library3.empty"));
            empty.getStyleClass().add("v2-muted");
            grid.getChildren().add(empty);
        }
    }

    /** 器械筛选用原始值存储，展示走本地化映射（英文界面不出现中文器械名）。 */
    private String equipmentLabel(String raw) {
        if (raw == null || raw.isBlank()) {
            return language.getString("library4.equipment.other");
        }
        String key = switch (raw) {
            case "杠铃" -> "library4.equipment.barbell";
            case "哑铃" -> "library4.equipment.dumbbell";
            case "壶铃" -> "library4.equipment.kettlebell";
            case "TRX&弹力带" -> "library4.equipment.bands";
            case "悍马机" -> "library4.equipment.hammer";
            case "史密斯机" -> "library4.equipment.smith";
            case "器械" -> "library4.equipment.machine";
            case "自重" -> "library4.equipment.bodyweight";
            default -> "library4.equipment.other";
        };
        return language.getString(key);
    }

    private Node card(Exercise exercise) {
        VBox card = new VBox(4);
        card.getStyleClass().add("library-card");
        Label name = new Label(exercise.getName());
        name.getStyleClass().add("library-name");
        name.setWrapText(true);
        Label meta = new Label((exercise.getMuscleGroup() == null ? ""
                : exercise.getMuscleGroup().getDescription()) + "  ·  "
                + equipmentLabel(ExerciseCatalog.equipmentOf(exercise))
                + (exercise.isWeighted() ? "  ·  " + language.getString("library4.weighted")
                        : "  ·  " + language.getString("library4.bodyweight")));
        meta.getStyleClass().add("library-meta");
        meta.setWrapText(true);
        card.getChildren().addAll(name, meta);
        card.setOnMouseClicked(e -> showGuide(exercise));
        return card;
    }

    private void showGuide(Exercise exercise) {
        String markdown = ExerciseGuideLibrary.hasGuide(exercise)
                ? ExerciseGuideLibrary.toMarkdown(exercise)
                : language.getString("library3.guide.missing");
        ui.content.ContentDocument document = ui.content.MarkdownContentParser.parse(markdown, null);
        Node content = ui.content.ContentRenderer.render(document);
        VBox wrap = new VBox(content);
        wrap.setPadding(new javafx.geometry.Insets(2, 4, 8, 2));
        guideScroll.setContent(wrap);
        detail.show(exercise.getName(),
                (exercise.getMuscleGroup() == null ? "" : exercise.getMuscleGroup().getDescription())
                        + "  ·  " + equipmentLabel(ExerciseCatalog.equipmentOf(exercise)),
                guideScroll);
    }

    /** 3.2.1：按名称选中动作并展示教学（截图/深链复用）。 */
    public void selectExercise(String name) {
        if (name == null) {
            return;
        }
        for (Exercise exercise : ExerciseCatalog.displayList(plan)) {
            if (exercise != null && name.equals(exercise.getName())) {
                showGuide(exercise);
                return;
            }
        }
    }

    /** 语言切换后刷新文案与动作卡。 */
    public void updateTexts() {
        manageButton.setText(language.getString("btn.manage.exercises"));
        searchField.setPromptText(language.getString("library3.search.prompt"));
        rebuildEquipmentFilter();
        prevPage.setText(language.getString("library4.prev"));
        nextPage.setText(language.getString("library4.next"));
        int index = 0;
        for (Node child : regionList.getChildren()) {
            if (child instanceof Button button) {
                if (index == 0) {
                    button.setText(language.getString("library3.region.all"));
                } else {
                    MuscleGroup group = MuscleGroup.values()[index - 1];
                    String[] groups = {"chest", "back", "legs", "shoulders", "arms", "core"};
                    if (index - 1 < groups.length) {
                        group = switch (groups[index - 1]) {
                            case "chest" -> MuscleGroup.CHEST;
                            case "back" -> MuscleGroup.BACK;
                            case "legs" -> MuscleGroup.LEGS;
                            case "shoulders" -> MuscleGroup.SHOULDERS;
                            case "arms" -> MuscleGroup.ARMS;
                            default -> MuscleGroup.CORE;
                        };
                    }
                    button.setText(group.getDescription());
                }
                index++;
            }
        }
        refresh();
    }

    private void rebuildEquipmentFilter() {
        String selected = equipmentFilter.getValue();
        java.util.LinkedHashSet<String> values = new java.util.LinkedHashSet<>();
        for (Exercise exercise : ExerciseCatalog.displayList(plan)) {
            if (exercise != null) {
                values.add(ExerciseCatalog.equipmentOf(exercise));
            }
        }
        equipmentFilter.getItems().setAll(ALL_EQUIPMENT);
        equipmentFilter.getItems().addAll(values);
        equipmentFilter.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(String raw) {
                return raw == null || ALL_EQUIPMENT.equals(raw)
                        ? language.getString("library4.equipment.all") : equipmentLabel(raw);
            }

            @Override
            public String fromString(String text) {
                return ALL_EQUIPMENT;
            }
        });
        if (selected != null && equipmentFilter.getItems().contains(selected)) {
            equipmentFilter.setValue(selected);
        } else {
            equipmentFilter.setValue(ALL_EQUIPMENT);
        }
    }
}
