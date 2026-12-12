package util;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;

/**
 * 日期显示格式工具：界面展示跟随当前语言 Locale，文件/数据交换仍用 ISO 格式。
 *
 * <p>数据存储、CSV/TXT 导出、备份文件名等必须保持 ISO（可解析、可排序），
 * 只有界面上给人看的文本才使用这里的格式化方法。
 */
public final class DateFormats {

    private DateFormats() {
    }

    private static Locale currentLocale() {
        return LanguageManager.getInstance().getCurrentLanguage().getLocale();
    }

    /** 界面列表/详情的完整日期（如 2026年11月6日 / Nov 6, 2026）。 */
    public static String display(LocalDate date) {
        if (date == null) {
            return "";
        }
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(currentLocale())
                .format(date);
    }

    /** 图表坐标轴等空间有限处的短日期（如 2026/11/6 / 11/6/26）。 */
    public static String shortDate(LocalDate date) {
        if (date == null) {
            return "";
        }
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)
                .withLocale(currentLocale())
                .format(date);
    }
}
