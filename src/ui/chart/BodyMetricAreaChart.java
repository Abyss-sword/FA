package ui.chart;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.chart.AreaChart;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Tooltip;
import javafx.scene.paint.Color;
import model.BodyMeasurement;
import util.LanguageManager;

/**
 * 身体指标面积图
 * 支持多序列：可配置多个指标（体重、体脂率、身高、各种围度等）
 */
public class BodyMetricAreaChart {
    
        
    // 颜色定义（半透明）
    private static final Color[] COLORS = {
        Color.rgb(33, 150, 243, 0.6),      // 蓝色 - 体重
        Color.rgb(156, 39, 176, 0.6),      // 紫色 - 体脂率
        Color.rgb(76, 175, 80, 0.6),        // 绿色 - 身高
        Color.rgb(255, 152, 0, 0.6),        // 橙色 - 臂围
        Color.rgb(244, 67, 54, 0.6),        // 红色 - 胸围
        Color.rgb(0, 188, 212, 0.6),        // 青色 - 腰围
        Color.rgb(121, 85, 72, 0.6),        // 棕色 - 前臂围
        Color.rgb(63, 81, 181, 0.6),        // 靛蓝 - 臀围
        Color.rgb(233, 30, 99, 0.6),        // 粉色 - 大腿围
        Color.rgb(255, 87, 34, 0.6),        // 深橙 - 小腿围
        Color.rgb(139, 195, 74, 0.6),       // 浅绿 - 颈围
        Color.rgb(96, 125, 139, 0.6)        // 蓝灰 - BMI
    };
    
    private final LanguageManager languageManager;
    
    public BodyMetricAreaChart() {
        this.languageManager = LanguageManager.getInstance();
    }
    
    /**
     * 创建身体指标面积图（新方法，支持多个可配置指标）
     * @param measurements 身体测量数据列表
     * @param selectedMetrics 选中的指标列表（如 "weight", "bodyFat", "height" 等）
     * @return JavaFX Node（AreaChart）
     */
    public Node createChart(List<BodyMeasurement> measurements, List<String> selectedMetrics) {
        if (measurements == null || measurements.isEmpty() || 
            selectedMetrics == null || selectedMetrics.isEmpty()) {
            return createEmptyChart();
        }
        
        // 按日期排序
        List<BodyMeasurement> sortedMeasurements = new ArrayList<>(measurements);
        sortedMeasurements.sort((m1, m2) -> m1.getDate().compareTo(m2.getDate()));
        
        // 创建坐标轴
        CategoryAxis xAxis = new CategoryAxis();
        xAxis.setLabel(languageManager.getString("chart.label.date"));
        xAxis.setAutoRanging(true);
        
        NumberAxis yAxis = new NumberAxis();
        yAxis.setLabel(languageManager.getString("chart.label.body.metric.value"));
        yAxis.setAutoRanging(true);
        yAxis.setForceZeroInRange(false);
        
        // 创建面积图
        AreaChart<String, Number> areaChart = new AreaChart<>(xAxis, yAxis);
        areaChart.setTitle(languageManager.getString("chart.title.body.metric.change"));
        areaChart.setLegendVisible(true);
        areaChart.setAnimated(false);
        // 添加样式类以便CSS选择器应用
        areaChart.getStyleClass().add("area-chart");
        
        int colorIndex = 0;
        
        // 为每个选中的指标创建序列
        for (String metric : selectedMetrics) {
            XYChart.Series<String, Number> series = new XYChart.Series<>();
            String seriesName = getMetricName(metric);
            series.setName(seriesName);
            
            boolean hasData = false;
            for (int i = 0; i < sortedMeasurements.size(); i++) {
                BodyMeasurement measurement = sortedMeasurements.get(i);
                Double value = getMetricValue(measurement, metric);
                
                if (value != null) {
                    String dateKey = util.DateFormats.shortDate(measurement.getDate());
                    XYChart.Data<String, Number> data = new XYChart.Data<>(dateKey, value);
                    series.getData().add(data);
                    hasData = true;
                    
                    // 添加 Tooltip（将在节点创建后安装）
                    final int index = i;
                    final Double finalValue = value;
                    data.nodeProperty().addListener((obs, oldNode, newNode) -> {
                        if (newNode != null) {
                            Tooltip tooltip = new Tooltip();
                            String dateStr = languageManager.getString("chart.tooltip.date");
                            String dateLabel = dateStr.contains(":") ? dateStr.split(":")[0] : "Date";
                            tooltip.setText(String.format("%s: %s\n%s: %.2f",
                                dateLabel,
                                util.DateFormats.shortDate(measurement.getDate()),
                                seriesName,
                                finalValue));
                            Tooltip.install(newNode, tooltip);
                        }
                    });
                }
            }
            
            // 只有当序列有数据时才添加到图表
            if (hasData) {
                areaChart.getData().add(series);
                
                // 为序列设置颜色（使用不透明版本以便图例清晰显示）
                final int currentColorIndex = colorIndex % COLORS.length;
                final Color seriesColor = COLORS[currentColorIndex];
                final String colorHex = toHexString(seriesColor);
                
                // 在序列节点创建后设置颜色
                Platform.runLater(() -> {
                    // 设置序列区域颜色
                    String style = String.format("-fx-background-color: %s;", colorHex);
                    if (series.getNode() != null) {
                        series.getNode().setStyle(style);
                    }
                    
                    // 设置序列数据点颜色
                    for (XYChart.Data<String, Number> data : series.getData()) {
                        if (data.getNode() != null) {
                            data.getNode().setStyle(style);
                        }
                    }
                });
                
                colorIndex++;
            }
        }
        
        if (areaChart.getData().isEmpty()) {
            return createEmptyChart();
        }
        
        // 使用CSS为每个序列设置颜色（更可靠的方法）
        Platform.runLater(() -> {
            int index = 0;
            for (XYChart.Series<String, Number> series : areaChart.getData()) {
                if (index < COLORS.length) {
                    Color color = COLORS[index % COLORS.length];
                    String colorHex = toHexString(color);
                    // 为序列节点设置颜色
                    if (series.getNode() != null) {
                        series.getNode().setStyle("-fx-background-color: transparent;");
                        javafx.scene.Node fill = series.getNode().lookup(".chart-series-area-fill");
                        if (fill != null) {
                            fill.setStyle("-fx-fill: " + toRgba(color, 0.16) + ";");
                        }
                        javafx.scene.Node line = series.getNode().lookup(".chart-series-area-line");
                        if (line != null) {
                            line.setStyle("-fx-stroke: " + colorHex + "; -fx-stroke-width: 2px;");
                        }
                    }
                }
                index++;
            }
            int legendIndex = 0;
            for (javafx.scene.Node symbol : areaChart.lookupAll(".chart-legend-item-symbol")) {
                Color color = COLORS[legendIndex % COLORS.length];
                symbol.setStyle("-fx-background-color: " + toHexString(color) + ";");
                legendIndex++;
            }
        });
        
        areaChart.setPrefSize(800, 400);
        
        return areaChart;
    }
    
    /**
     * 创建身体指标面积图（兼容旧方法）
     * @param metrics 身体指标列表
     * @return JavaFX Node（AreaChart）
     */
    public Node createChart(List<model.BodyMetric> metrics) {
        if (metrics == null || metrics.isEmpty()) {
            return createEmptyChart();
        }
        
        // 转换为 BodyMeasurement 列表
        List<BodyMeasurement> measurements = new ArrayList<>();
        for (model.BodyMetric metric : metrics) {
            BodyMeasurement measurement = new BodyMeasurement(metric.getDate());
            measurement.setWeight(metric.getWeight());
            measurement.setBodyFatPercentage(metric.getBodyFatPercentage());
            measurements.add(measurement);
        }
        
        // 使用新方法，默认选择体重和体脂率
        List<String> defaultMetrics = new ArrayList<>();
        defaultMetrics.add("weight");
        defaultMetrics.add("bodyFat");
        
        return createChart(measurements, defaultMetrics);
    }
    
    /**
     * 获取指标值
     */
    private Double getMetricValue(BodyMeasurement measurement, String metric) {
        switch (metric) {
            case "weight":
                return measurement.getWeight();
            case "height":
                return measurement.getHeight();
            case "bodyFat":
                return measurement.getBodyFatPercentage();
            case "arm":
                return measurement.getArmCircumference();
            case "chest":
                return measurement.getChestCircumference();
            case "waist":
                return measurement.getWaistCircumference();
            case "forearm":
                return measurement.getForearmCircumference();
            case "hip":
                return measurement.getHipCircumference();
            case "thigh":
                return measurement.getThighCircumference();
            case "calf":
                return measurement.getCalfCircumference();
            case "neck":
                return measurement.getNeckCircumference();
            case "bmi":
                return measurement.calculateBMI();
            default:
                return null;
        }
    }
    
    /**
     * 获取指标显示名称
     */
    private String getMetricName(String metric) {
        switch (metric) {
            case "weight":
                return languageManager.getString("body.data.metric.weight") + " (kg)";
            case "height":
                return languageManager.getString("body.data.metric.height") + " (cm)";
            case "bodyFat":
                return languageManager.getString("body.data.metric.bodyFat") + " (%)";
            case "arm":
                return languageManager.getString("body.data.metric.arm") + " (cm)";
            case "chest":
                return languageManager.getString("body.data.metric.chest") + " (cm)";
            case "waist":
                return languageManager.getString("body.data.metric.waist") + " (cm)";
            case "forearm":
                return languageManager.getString("body.data.metric.forearm") + " (cm)";
            case "hip":
                return languageManager.getString("body.data.metric.hip") + " (cm)";
            case "thigh":
                return languageManager.getString("body.data.metric.thigh") + " (cm)";
            case "calf":
                return languageManager.getString("body.data.metric.calf") + " (cm)";
            case "neck":
                return languageManager.getString("body.data.metric.neck") + " (cm)";
            case "bmi":
                return languageManager.getString("body.data.metric.bmi");
            default:
                return metric;
        }
    }
    
    private Node createEmptyChart() {
        CategoryAxis xAxis = new CategoryAxis();
        NumberAxis yAxis = new NumberAxis();
        AreaChart<String, Number> areaChart = new AreaChart<>(xAxis, yAxis);
        areaChart.setTitle(languageManager.getString("chart.title.body.metric.change.empty"));
        areaChart.setPrefSize(800, 400);
        // 添加样式类以便CSS选择器应用
        areaChart.getStyleClass().add("area-chart");
        return areaChart;
    }
    
    /**
     * 将 Color 转换为十六进制字符串
     */
    private String toRgba(Color color, double alpha) {
        return String.format("rgba(%d,%d,%d,%.2f)",
                (int) (color.getRed() * 255),
                (int) (color.getGreen() * 255),
                (int) (color.getBlue() * 255), alpha);
    }

    private String toHexString(Color color) {
        return String.format("#%02X%02X%02X",
            (int) (color.getRed() * 255),
            (int) (color.getGreen() * 255),
            (int) (color.getBlue() * 255));
    }
}

