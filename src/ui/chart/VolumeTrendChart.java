package ui.chart;

import java.time.LocalDate;
import java.util.List;
import javafx.scene.Node;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Tooltip;
import javafx.util.StringConverter;
import service.ChartDataService.VolumeDataPoint;
import util.LanguageManager;

/**
 * 训练量趋势图表
 * 使用 LineChart 展示训练量随时间的变化
 */
public class VolumeTrendChart {
    
        private final LanguageManager languageManager;
    
    public VolumeTrendChart() {
        this.languageManager = LanguageManager.getInstance();
    }
    
    /**
     * 创建训练量趋势图表
     * @param dataPoints 训练量数据点列表
     * @return JavaFX Node（LineChart）
     */
    public Node createChart(List<VolumeDataPoint> dataPoints) {
        if (dataPoints == null || dataPoints.isEmpty()) {
            return createEmptyChart();
        }
        
        // 创建坐标轴
        NumberAxis xAxis = new NumberAxis();
        xAxis.setLabel(languageManager.getString("chart.label.date"));
        xAxis.setAutoRanging(false);
        xAxis.setLowerBound(0);
        xAxis.setUpperBound(Math.max(1, dataPoints.size() - 1));
        xAxis.setTickUnit(Math.max(1, Math.ceil(dataPoints.size() / 6.0)));
        xAxis.setTickLabelFormatter(new StringConverter<>() {
            @Override
            public String toString(Number value) {
                if (value == null) {
                    return "";
                }
                int index = (int) Math.round(value.doubleValue());
                if (index < 0 || index >= dataPoints.size()) {
                    return "";
                }
                return util.DateFormats.shortDate(dataPoints.get(index).getDate());
            }

            @Override
            public Number fromString(String text) {
                return 0;
            }
        });

        NumberAxis yAxis = new NumberAxis();
        yAxis.setLabel(languageManager.getString("chart.label.volume.unit"));
        yAxis.setAutoRanging(true);
        yAxis.setForceZeroInRange(true);

        // 创建折线图
        LineChart<Number, Number> lineChart = new LineChart<>(xAxis, yAxis);
        lineChart.setTitle(languageManager.getString("chart.title.volume.trend"));
        lineChart.setCreateSymbols(true);
        lineChart.setAnimated(false);
        lineChart.setLegendVisible(true);
        lineChart.setMinHeight(320);
        
        // 创建数据系列
        XYChart.Series<Number, Number> series = new XYChart.Series<>();
        series.setName(languageManager.getString("chart.label.volume"));
        
        // 添加数据点
        for (int i = 0; i < dataPoints.size(); i++) {
            VolumeDataPoint point = dataPoints.get(i);
            series.getData().add(new XYChart.Data<>(i, point.getVolume()));
        }

        lineChart.getData().add(series);

        // 数据节点要等 series 挂到 chart 后才存在，Tooltip 必须在这之后安装，
        // 否则 getNode() 为 null，提示会静默失效
        for (int i = 0; i < dataPoints.size(); i++) {
            VolumeDataPoint point = dataPoints.get(i);
            XYChart.Data<Number, Number> data = series.getData().get(i);
            if (data.getNode() == null) {
                continue;
            }
            Tooltip tooltip = new Tooltip();
            tooltip.setText(String.format(languageManager.getString("chart.tooltip.volume"),
                    util.DateFormats.shortDate(point.getDate()),
                    point.getVolume()));
            Tooltip.install(data.getNode(), tooltip);
        }
        
        // 设置样式
        lineChart.setPrefSize(800, 400);
        
        return lineChart;
    }
    
    private Node createEmptyChart() {
        NumberAxis xAxis = new NumberAxis();
        NumberAxis yAxis = new NumberAxis();
        LineChart<Number, Number> lineChart = new LineChart<>(xAxis, yAxis);
        lineChart.setTitle(languageManager.getString("chart.title.volume.trend.empty"));
        lineChart.setPrefSize(800, 400);
        return lineChart;
    }
}

