package model;

import java.io.Serializable;
import java.time.LocalDate;

/**
 * 疲劳记录类
 * 记录某一天的疲劳分数
 */
public class FatigueRecord implements Serializable {
    private static final long serialVersionUID = 1L;
    
    private final LocalDate date;
    private final double fatigueScore;  // 疲劳分数 (0-100)
    
    /**
     * 构造函数
     * @param date 记录日期
     * @param fatigueScore 疲劳分数 (0-100)
     */
    public FatigueRecord(LocalDate date, double fatigueScore) {
        if (date == null) {
            throw new IllegalArgumentException("记录日期不能为null");
        }
        if (fatigueScore < 0 || fatigueScore > 100) {
            throw new IllegalArgumentException("疲劳分数必须在0-100之间");
        }
        this.date = date;
        this.fatigueScore = fatigueScore;
    }
    
    /**
     * 获取记录日期
     */
    public LocalDate getDate() {
        return date;
    }
    
    /**
     * 获取疲劳分数
     */
    public double getFatigueScore() {
        return fatigueScore;
    }
    
    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (obj == null || getClass() != obj.getClass()) return false;
        FatigueRecord that = (FatigueRecord) obj;
        return date.equals(that.date);
    }
    
    @Override
    public int hashCode() {
        return date.hashCode();
    }
    
    @Override
    public String toString() {
        return "FatigueRecord{date=" + date + ", fatigueScore=" + fatigueScore + "}";
    }
}

