package ui.shell;

import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import util.LanguageManager;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 页内子导航（分段控件），替代嵌套 TabPane。
 *
 * <p>训练页（计划与日程 / 历史记录 / 动作库）与教练页（概览 / 综合报告 / 深度分析 / AI 教练）共用。
 * 只承担“切换视图”的职责，不保存业务状态；调用方在 {@link #setOnChange} 里决定展示哪个节点。
 */
public final class SegmentedControl extends HBox {

    /** 一个分段：稳定 id + i18n key。 */
    public record Item(String id, String textKey) {
    }

    private final List<Item> items = new ArrayList<>();
    private final List<Button> buttons = new ArrayList<>();
    private final LanguageManager language = LanguageManager.getInstance();
    private Consumer<String> onChange = id -> { };
    private String selectedId;

    public SegmentedControl(Item... items) {
        this(Orientation.HORIZONTAL, items);
    }

    public SegmentedControl(Orientation orientation, Item... items) {
        getStyleClass().add("segmented");
        setAlignment(Pos.CENTER_LEFT);
        if (orientation == Orientation.VERTICAL) {
            getStyleClass().add("segmented-vertical");
            VBox.setVgrow(this, javafx.scene.layout.Priority.NEVER);
        }
        for (Item item : items) {
            this.items.add(item);
            Button button = new Button(language.getString(item.textKey()));
            button.getStyleClass().add("segmented-item");
            button.setFocusTraversable(false);
            button.setMinWidth(REGION_USE_PREF);
            button.setOnAction(event -> select(item.id()));
            button.setId("seg-" + item.id());
            buttons.add(button);
            getChildren().add(button);
        }
        if (!this.items.isEmpty()) {
            select(this.items.get(0).id());
        }
    }

    private static final double REGION_USE_PREF = javafx.scene.layout.Region.USE_PREF_SIZE;

    /** 切换回调。 */
    public void setOnChange(Consumer<String> onChange) {
        this.onChange = onChange == null ? id -> { } : onChange;
    }

    /** 当前选中的分段 id。 */
    public String selectedId() {
        return selectedId;
    }

    /** 选中一个分段；会触发回调（即使 id 与当前相同，便于刷新内容）。 */
    public void select(String id) {
        if (id == null) {
            return;
        }
        boolean known = false;
        for (int i = 0; i < items.size(); i++) {
            boolean active = items.get(i).id().equals(id);
            known = known || active;
            Button button = buttons.get(i);
            button.getStyleClass().remove("segmented-item-active");
            if (active) {
                button.getStyleClass().add("segmented-item-active");
            }
        }
        if (!known) {
            return;
        }
        selectedId = id;
        onChange.accept(id);
    }

    /** 语言切换后刷新文案（三段式的 id 不变）。 */
    public void updateTexts() {
        for (int i = 0; i < items.size(); i++) {
            buttons.get(i).setText(language.getString(items.get(i).textKey()));
        }
    }
}
