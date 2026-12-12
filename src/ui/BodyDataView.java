package ui;

import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import model.BodyMeasurement;
import model.TrainingPlan;
import ui.components.EmptyState;
import ui.components.MetricCard;
import ui.components.PageHeader;
import ui.components.SectionHeader;
import util.DateFormats;
import util.LanguageManager;
import util.Units;

import java.text.MessageFormat;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * 「进展」页的身体数据面板。
 *
 * <p>一屏回答三件事：现在多少、离目标多远、最近怎么变。
 * <ul>
 *   <li>页头只有一个主按钮「记录当前数据」；设目标是次按钮，其余（对比、历史、图表、趋势与照片、
 *       照片时间轴、导入、导出）收进「更多」；</li>
 *   <li>每项指标一张卡：当前值、距目标的差、较上次的变化；没有的数据不显示卡，不补 0；</li>
 *   <li>体重用折线画在真实日期轴上。纵轴不从 0 开始，但范围至少 4 个单位，避免把 0.2 的波动画成满高。</li>
 * </ul>
 *
 * <p>具体业务对话框仍由宿主 MainView 通过回调打开。
 */
public final class BodyDataView {

    /** 页面上各入口的回调。 */
    public record Actions(Runnable addCurrent, Runnable setTarget, Runnable compare, Runnable viewHistory,
                          Runnable chart, Runnable trends, Runnable photos, Runnable load, Runnable export) {
    }

    /** 折线最多画最近多少次体重记录。 */
    static final int TREND_LIMIT = 30;
    /** 体重纵轴的最小跨度（显示单位），防止小波动被放大。 */
    static final double MIN_WEIGHT_SPAN = 4.0;

    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final TrainingPlan plan;
    private final Actions actions;

    private final PageHeader header = new PageHeader("");
    private final Button btnAddCurrent = new Button();
    private final Button btnSetTarget = new Button();
    private final MenuButton menuMore = new MenuButton();
    private final MenuItem miCompare = new MenuItem();
    private final MenuItem miHistory = new MenuItem();
    private final MenuItem miChart = new MenuItem();
    private final MenuItem miTrends = new MenuItem();
    private final MenuItem miPhotos = new MenuItem();
    private final MenuItem miLoad = new MenuItem();
    private final MenuItem miExport = new MenuItem();
    private final VBox body = new VBox(16);

    public BodyDataView(TrainingPlan plan, Actions actions) {
        this.plan = plan;
        this.actions = actions;

        // 一屏只留一个主按钮：记录当前数据
        btnAddCurrent.setId("body-add-current");
        btnAddCurrent.getStyleClass().addAll("modern-button", "button-primary");
        btnAddCurrent.setMinWidth(Region.USE_PREF_SIZE);
        btnAddCurrent.setOnAction(e -> {
            actions.addCurrent().run();
            refresh();
        });
        btnSetTarget.getStyleClass().addAll("modern-button", "button-default");
        btnSetTarget.setMinWidth(Region.USE_PREF_SIZE);
        btnSetTarget.setOnAction(e -> {
            actions.setTarget().run();
            refresh();
        });
        menuMore.getStyleClass().addAll("modern-button", "button-quiet");
        menuMore.setMinWidth(Region.USE_PREF_SIZE);
        miCompare.setOnAction(e -> actions.compare().run());
        miHistory.setOnAction(e -> {
            actions.viewHistory().run();
            refresh();
        });
        miChart.setOnAction(e -> actions.chart().run());
        miTrends.setOnAction(e -> actions.trends().run());
        miPhotos.setOnAction(e -> actions.photos().run());
        miLoad.setOnAction(e -> {
            actions.load().run();
            refresh();
        });
        miExport.setOnAction(e -> actions.export().run());
        menuMore.getItems().addAll(miHistory, miCompare, miChart, new SeparatorMenuItem(),
                miTrends, miPhotos, new SeparatorMenuItem(), miLoad, miExport);
        header.setActions(btnAddCurrent, btnSetTarget, menuMore);
        updateTexts();
    }

    /** 构建视图。 */
    public Node createView() {
        VBox mainBox = new VBox(16, header, body);
        mainBox.setPadding(new Insets(24, 28, 28, 28));
        mainBox.getStyleClass().add("body-data-view");
        ScrollPane scroll = PageLayout.scroll(mainBox);
        scroll.getStyleClass().add("body-data-scroll");
        refresh();
        return scroll;
    }

    /** 根据计划里的身体数据重建指标卡与趋势。 */
    public void refresh() {
        body.getChildren().clear();
        List<BodyMeasurement> all = sortedMeasurements();
        BodyMeasurement latest = all.isEmpty() ? null : all.get(all.size() - 1);
        header.setSubtitle(latest == null
                ? text("body.header.none")
                : format("body.header.last", DateFormats.display(latest.getDate())));

        if (latest == null) {
            Button first = new Button(text("button.add.current.data"));
            first.getStyleClass().addAll("modern-button", "button-primary");
            first.setOnAction(e -> btnAddCurrent.fire());
            body.getChildren().add(new EmptyState(text("body.empty.title"), text("body.empty.hint"), first));
            return;
        }

        Node cards = createMetricCards();
        if (cards != null) {
            body.getChildren().add(cards);
        }
        body.getChildren().add(createWeightTrendSection());
    }

    /** 3.2：供进展工作空间复用的指标卡（没有数据时返回 null）。 */
    public Node createMetricCards() {
        List<BodyMeasurement> all = sortedMeasurements();
        if (all.isEmpty()) {
            return null;
        }
        BodyMeasurement latest = all.get(all.size() - 1);
        BodyMeasurement target = plan.getBodyDataManager().getTargetMeasurement();
        FlowPane cards = new FlowPane(12, 12);
        cards.setId("body-metric-cards");
        for (Metric metric : metrics()) {
            Double current = metric.getter().apply(latest);
            Double goal = target == null ? null : metric.getter().apply(target);
            if (current == null && goal == null) {
                continue;
            }
            Double before = lastKnownBefore(all, metric.getter());
            cards.getChildren().add(card(metric, current, goal, before));
        }
        return cards.getChildren().isEmpty() ? null : cards;
    }

    /** 3.2：供进展工作空间复用的体重趋势卡。 */
    public Node createWeightTrendSection() {
        return trendSection(sortedMeasurements(), plan.getBodyDataManager().getTargetMeasurement());
    }

    /** 3.2：按日期升序的身体数据快照（不可变副本）。 */
    public List<BodyMeasurement> measurements() {
        return List.copyOf(sortedMeasurements());
    }

    // ---- 指标卡 ----

    /** 一项身体指标：文案键、取值方式、单位与显示换算。 */
    private record Metric(String labelKey, Function<BodyMeasurement, Double> getter, Kind kind) {
    }

    private enum Kind { WEIGHT, LENGTH, PERCENT, PLAIN }

    private static List<Metric> metrics() {
        return List.of(
                new Metric("body.data.metric.weight", BodyMeasurement::getWeight, Kind.WEIGHT),
                new Metric("body.data.metric.bodyFat", BodyMeasurement::getBodyFatPercentage, Kind.PERCENT),
                new Metric("body.data.metric.bmi", BodyMeasurement::calculateBMI, Kind.PLAIN),
                new Metric("body.data.metric.waist", BodyMeasurement::getWaistCircumference, Kind.LENGTH),
                new Metric("body.data.metric.chest", BodyMeasurement::getChestCircumference, Kind.LENGTH),
                new Metric("body.data.metric.hip", BodyMeasurement::getHipCircumference, Kind.LENGTH),
                new Metric("body.data.metric.arm", BodyMeasurement::getArmCircumference, Kind.LENGTH),
                new Metric("body.data.metric.forearm", BodyMeasurement::getForearmCircumference, Kind.LENGTH),
                new Metric("body.data.metric.thigh", BodyMeasurement::getThighCircumference, Kind.LENGTH),
                new Metric("body.data.metric.calf", BodyMeasurement::getCalfCircumference, Kind.LENGTH),
                new Metric("body.data.metric.neck", BodyMeasurement::getNeckCircumference, Kind.LENGTH),
                new Metric("body.data.metric.height", BodyMeasurement::getHeight, Kind.LENGTH));
    }

    private MetricCard card(Metric metric, Double current, Double goal, Double before) {
        String unit = unit(metric.kind());
        String value = current == null ? text("body.card.no.value") : number(display(metric.kind(), current));
        List<String> hints = new ArrayList<>();
        if (goal == null) {
            hints.add(text("body.card.no.target"));
        } else if (current == null) {
            hints.add(format("body.card.target", withUnit(number(display(metric.kind(), goal)), unit)));
        } else {
            double gap = display(metric.kind(), goal) - display(metric.kind(), current);
            hints.add(Math.abs(gap) < 0.05
                    ? text("body.card.reached")
                    : format("body.card.gap", withUnit(signed(gap), unit)));
        }
        if (current != null && before != null) {
            double change = display(metric.kind(), current) - display(metric.kind(), before);
            hints.add(format("body.card.since.last", withUnit(signed(change), unit)));
        }
        MetricCard card = new MetricCard(text(metric.labelKey()), value, current == null ? null : unit,
                String.join("  ·  ", hints));
        card.setPrefWidth(212);
        card.setMinWidth(180);
        if (metric.kind() == Kind.WEIGHT) {
            card.setAccent(MetricCard.Accent.PRIMARY);
        }
        return card;
    }

    /** 最新一条之前，最近一次有该指标的值；没有时返回 null。 */
    private static Double lastKnownBefore(List<BodyMeasurement> sorted, Function<BodyMeasurement, Double> getter) {
        for (int i = sorted.size() - 2; i >= 0; i--) {
            Double value = getter.apply(sorted.get(i));
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    // ---- 体重趋势 ----

    private Node trendSection(List<BodyMeasurement> all, BodyMeasurement target) {
        List<BodyMeasurement> weights = new ArrayList<>(all);
        weights.removeIf(item -> item.getWeight() == null);
        if (weights.size() > TREND_LIMIT) {
            weights = new ArrayList<>(weights.subList(weights.size() - TREND_LIMIT, weights.size()));
        }
        VBox card = new VBox(8);
        card.getStyleClass().add("today-card");
        card.setPadding(new Insets(16));
        card.getChildren().add(new SectionHeader(text("body.data.trend")));
        if (weights.isEmpty()) {
            Label empty = new Label(text("body.data.trend.empty"));
            empty.getStyleClass().add("label-info");
            card.getChildren().add(empty);
            return card;
        }
        Double targetWeight = target == null ? null : target.getWeight();
        card.getChildren().add(weightChart(weights, targetWeight));
        String caption = weights.size() == 1
                ? text("body.trend.single")
                : format("body.trend.caption", weights.size());
        if (targetWeight != null) {
            caption += "  ·  " + format("body.trend.target",
                    withUnit(number(Units.weightToDisplay(targetWeight)), Units.weightUnit()));
        }
        Label captionLabel = new Label(caption);
        captionLabel.getStyleClass().add("label-info");
        captionLabel.setWrapText(true);
        card.getChildren().add(captionLabel);
        return card;
    }

    private LineChart<Number, Number> weightChart(List<BodyMeasurement> weights, Double targetWeightKg) {
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (BodyMeasurement item : weights) {
            double value = Units.weightToDisplay(item.getWeight());
            min = Math.min(min, value);
            max = Math.max(max, value);
        }
        Double targetDisplay = targetWeightKg == null ? null : Units.weightToDisplay(targetWeightKg);
        double[] range = weightRange(min, max, targetDisplay);

        long firstDay = weights.get(0).getDate().toEpochDay();
        long lastDay = weights.get(weights.size() - 1).getDate().toEpochDay();
        long span = Math.max(1, lastDay - firstDay);
        NumberAxis xAxis = new NumberAxis(firstDay - 1, lastDay + 1, Math.max(1, Math.ceil((span + 2) / 6.0)));
        xAxis.setMinorTickVisible(false);
        DateTimeFormatter dayFormat = DateTimeFormatter.ofPattern("MM-dd");
        xAxis.setTickLabelFormatter(new StringConverter<>() {
            @Override
            public String toString(Number value) {
                return LocalDate.ofEpochDay(value.longValue()).format(dayFormat);
            }

            @Override
            public Number fromString(String string) {
                return 0;
            }
        });
        NumberAxis yAxis = new NumberAxis(range[0], range[1], range[2]);
        yAxis.setMinorTickVisible(false);
        yAxis.setLabel(Units.weightUnit());

        LineChart<Number, Number> chart = new LineChart<>(xAxis, yAxis);
        chart.setId("body-weight-chart");
        chart.getStyleClass().add("body-trend-chart");
        chart.setAnimated(false);
        chart.setLegendVisible(false);
        chart.setCreateSymbols(true);
        chart.setMinHeight(220);
        chart.setPrefHeight(260);
        chart.setMaxWidth(Double.MAX_VALUE);

        XYChart.Series<Number, Number> series = new XYChart.Series<>();
        for (BodyMeasurement item : weights) {
            series.getData().add(new XYChart.Data<>(item.getDate().toEpochDay(),
                    Units.weightToDisplay(item.getWeight())));
        }
        chart.getData().add(series);
        if (targetDisplay != null) {
            XYChart.Series<Number, Number> targetLine = new XYChart.Series<>();
            targetLine.getData().add(new XYChart.Data<>(firstDay - 1, targetDisplay));
            targetLine.getData().add(new XYChart.Data<>(lastDay + 1, targetDisplay));
            chart.getData().add(targetLine);
        }
        // 数据节点要等 series 挂到 chart 后才存在
        for (int i = 0; i < weights.size(); i++) {
            Node node = series.getData().get(i).getNode();
            if (node != null) {
                BodyMeasurement item = weights.get(i);
                Tooltip.install(node, new Tooltip(DateFormats.display(item.getDate()) + "  "
                        + withUnit(number(Units.weightToDisplay(item.getWeight())), Units.weightUnit())));
            }
        }
        return chart;
    }

    /**
     * 体重纵轴范围：{下限, 上限, 刻度}。
     *
     * <p>范围包含全部记录与目标值，上下各留一点余量，且跨度不小于 {@link #MIN_WEIGHT_SPAN}，
     * 所以 0.2 的日常波动只占图高的一小段。
     */
    static double[] weightRange(double min, double max, Double target) {
        double low = target == null ? min : Math.min(min, target);
        double high = target == null ? max : Math.max(max, target);
        double span = high - low;
        if (span < MIN_WEIGHT_SPAN) {
            double middle = (high + low) / 2;
            low = middle - MIN_WEIGHT_SPAN / 2;
            high = middle + MIN_WEIGHT_SPAN / 2;
            span = MIN_WEIGHT_SPAN;
        }
        double padding = span * 0.1;
        double tick = span <= 5 ? 1 : span <= 12 ? 2 : span <= 30 ? 5 : 10;
        double lower = Math.max(0, Math.floor((low - padding) / tick) * tick);
        double upper = Math.ceil((high + padding) / tick) * tick;
        return new double[] {lower, upper, tick};
    }

    // ---- 文案与格式 ----

    /** 语言切换后刷新标题/按钮文案与内容。 */
    public void updateTexts() {
        header.setTitle(text("body.data.title"));
        btnAddCurrent.setText(text("button.add.current.data"));
        btnSetTarget.setText(text("button.set.target.data"));
        menuMore.setText(text("button.more"));
        miCompare.setText(text("button.compare.data"));
        miHistory.setText(text("button.view.history"));
        miChart.setText(text("button.body.data.chart"));
        miTrends.setText(text("button.trend.view"));
        miPhotos.setText(text("btn.photo.timeline"));
        miLoad.setText(text("button.load.body.data"));
        miExport.setText(text("button.export.body.data"));
        refresh();
    }

    private List<BodyMeasurement> sortedMeasurements() {
        List<BodyMeasurement> all = new ArrayList<>(plan.getBodyDataManager().getAllMeasurements());
        all.removeIf(item -> item == null || item.getDate() == null);
        all.sort(Comparator.comparing(BodyMeasurement::getDate));
        return all;
    }

    private static double display(Kind kind, double stored) {
        return switch (kind) {
            case WEIGHT -> Units.weightToDisplay(stored);
            case LENGTH -> Units.lengthToDisplay(stored);
            default -> stored;
        };
    }

    private static String unit(Kind kind) {
        return switch (kind) {
            case WEIGHT -> Units.weightUnit();
            case LENGTH -> Units.lengthUnit();
            case PERCENT -> "%";
            case PLAIN -> "";
        };
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    /** 带正负号的一位小数；减号用 U+2212，和数字等宽对齐更清楚。 */
    private static String signed(double value) {
        double rounded = Math.round(value * 10) / 10.0;
        if (rounded == 0) {
            return "0.0";
        }
        return (rounded > 0 ? "+" : "\u2212") + String.format(Locale.ROOT, "%.1f", Math.abs(rounded));
    }

    private static String withUnit(String value, String unit) {
        return unit == null || unit.isEmpty() ? value : "%".equals(unit) ? value + unit : value + " " + unit;
    }

    private String text(String key) {
        return languageManager.getString(key);
    }

    private String format(String key, Object... args) {
        return MessageFormat.format(text(key), args);
    }
}
