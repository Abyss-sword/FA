package ui.chart;

import java.time.LocalDate;
import java.util.List;
import javafx.scene.Node;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Tooltip;
import javafx.util.StringConverter;
import service.StatisticsService.RollingAverageData;
import util.LanguageManager;

/**
 * 进度滚动平均图表
 * 展示 7 天滚动平均训练量
 */
public class ProgressRollingAverageChart {
    
        private final LanguageManager languageManager;
    
    public ProgressRollingAverageChart() {
        this.languageManager = LanguageManager.getInstance();
    }
    
    /**
     * 创建滚动平均图表
     * @param rollingData 滚动平均数据列表
     * @return JavaFX Node（LineChart）
     */
    public Node createChart(List<RollingAverageData> rollingData) {
        if (rollingData == null || rollingData.isEmpty()) {
            return createEmptyChart();
        }
        
        // 创建坐标轴
        NumberAxis xAxis = new NumberAxis();
        xAxis.setLabel(languageManager.getString("chart.label.date"));
        xAxis.setAutoRanging(false);
        xAxis.setLowerBound(0);
        xAxis.setUpperBound(Math.max(1, rollingData.size() - 1));
        xAxis.setTickUnit(Math.max(1, Math.ceil(rollingData.size() / 6.0)));
        xAxis.setTickLabelFormatter(new StringConverter<>() {
            @Override
            public String toString(Number value) {
                if (value == null) {
                    return "";
                }
                int index = (int) Math.round(value.doubleValue());
                if (index < 0 || index >= rollingData.size()) {
                    return "";
                }
                return util.DateFormats.shortDate(rollingData.get(index).getDate());
            }

            @Override
            public Number fromString(String text) {
                return 0;
            }
        });

        NumberAxis yAxis = new NumberAxis();
        yAxis.setLabel(languageManager.getString("chart.label.rolling.average.volume.unit"));
        yAxis.setAutoRanging(true);
        yAxis.setForceZeroInRange(true);

        // 创建折线图
        LineChart<Number, Number> lineChart = new LineChart<>(xAxis, yAxis);
        lineChart.setTitle(languageManager.getString("chart.title.progress.rolling"));
        lineChart.setCreateSymbols(true);
        lineChart.setAnimated(false);
        lineChart.setLegendVisible(true);
        lineChart.setMinHeight(320);
        
        // 创建数据系列
        XYChart.Series<Number, Number> series = new XYChart.Series<>();
        series.setName(languageManager.getString("chart.label.rolling.average"));
        
        // 添加数据点
        for (int i = 0; i < rollingData.size(); i++) {
            RollingAverageData data = rollingData.get(i);
            series.getData().add(new XYChart.Data<>(i, data.getAverage()));
        }

        lineChart.getData().add(series);

        // 数据节点要等 series 挂到 chart 后才存在，Tooltip 必须在这之后安装
        for (int i = 0; i < rollingData.size(); i++) {
            RollingAverageData data = rollingData.get(i);
            XYChart.Data<Number, Number> chartData = series.getData().get(i);
            if (chartData.getNode() == null) {
                continue;
            }
            Tooltip tooltip = new Tooltip();
            tooltip.setText(String.format(languageManager.getString("chart.tooltip.rolling.average"),
                    util.DateFormats.shortDate(data.getDate()),
                    data.getAverage()));
            Tooltip.install(chartData.getNode(), tooltip);
        }
        
        // 设置样式
        lineChart.setPrefSize(800, 400);
        
        return lineChart;
    }
    
    private Node createEmptyChart() {
        NumberAxis xAxis = new NumberAxis();
        NumberAxis yAxis = new NumberAxis();
        LineChart<Number, Number> lineChart = new LineChart<>(xAxis, yAxis);
        lineChart.setTitle(languageManager.getString("chart.title.progress.rolling.empty"));
        lineChart.setPrefSize(800, 400);
        return lineChart;
    }
}

