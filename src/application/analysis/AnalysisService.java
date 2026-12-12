package application.analysis;

import intelligence.DataCompleteness;
import intelligence.ExerciseMetaPort;
import model.TrainingPlan;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 深度分析数据层统一入口（AN-01）：五视图查询、时间窗、过滤、来源、缺失、缓存、分页。
 *
 * <p>职责边界：</p>
 * <ul>
 *   <li>只读查询/聚合：不写数据库、不做 UI、不导出文件（导出交给 {@link AnalysisExporter}）；</li>
 *   <li>每次查询先算数据指纹（相关表 count/max/聚合），指纹变化自动重算；
 *       UI 在完成编辑后也可调用 {@link #invalidateAll()} 显式失效；</li>
 *   <li>结果中的每个点/明细行都带 sourceIds，可下钻到原始记录；
 *   <li>无数据/样本不足返回空序列 + INSUFFICIENT，绝不虚构趋势或用 0 补齐；</li>
 *   <li>线程安全：查询只读数据库、缓存内部同步，可在 JavaFX Task 等后台线程调用做长历史聚合。</li>
 * </ul>
 *
 * <p>典型用法：</p>
 * <pre>{@code
 * AnalysisService service = new AnalysisService();
 * AnalysisResult body = service.query(plan, AnalysisView.BODY, AnalysisWindow.last30Days(),
 *         AnalysisFilter.none(), AnalysisPaging.none());
 * for (AnalysisSeries series : body.series()) { ... }
 * }</pre>
 */
public final class AnalysisService {

    /** 分析层算法版本（与序列 algorithmVersion 对齐的入口版本）。 */
    public static final String ALGORITHM_VERSION = AnalysisSupport.ALGORITHM_VERSION;

    private final AnalysisDataSource dataSource;
    private final ExerciseMetaPort metaPortOverride;
    private final AnalysisOptions options;
    private final Clock clock;
    private final ZoneId zone;
    private final AnalysisCache cache;
    private volatile ExerciseMetaPort resolvedMetaPort;

    /** 生产构造：JDBC 只读数据源 + 数据库动作元数据 + 默认选项 + 系统时钟。 */
    public AnalysisService() {
        this(new JdbcAnalysisDataSource(), null, null, null, null);
    }

    /** 使用指定数据源（测试/后台聚合）。 */
    public AnalysisService(AnalysisDataSource dataSource) {
        this(dataSource, null, null, null, null);
    }

    /** 使用指定数据源与动作元数据端口（测试可注入固定肌群映射）。 */
    public AnalysisService(AnalysisDataSource dataSource, ExerciseMetaPort metaPort) {
        this(dataSource, metaPort, null, null, null);
    }

    /** 完整构造：数据源、动作元数据端口（null=用数据源提供）、算法选项、时钟、时区。 */
    public AnalysisService(AnalysisDataSource dataSource, ExerciseMetaPort metaPort,
                           AnalysisOptions options, Clock clock, ZoneId zone) {
        if (dataSource == null) {
            throw new IllegalArgumentException("分析数据源不能为空");
        }
        this.dataSource = dataSource;
        this.metaPortOverride = metaPort;
        this.options = options == null ? AnalysisOptions.defaults() : options;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
        this.zone = zone == null ? this.clock.getZone() : zone;
        this.cache = new AnalysisCache();
    }

    /** 数据源（只读，测试/诊断用）。 */
    public AnalysisDataSource dataSource() {
        return dataSource;
    }

    /** 算法选项。 */
    public AnalysisOptions options() {
        return options;
    }

    /** 会话内缓存（可读取统计或显式清除）。 */
    public AnalysisCache cache() {
        return cache;
    }

    /** 缓存统计。 */
    public AnalysisCache.Stats cacheStats() {
        return cache.stats();
    }

    /** 显式失效全部缓存（编辑完成/导入/迁移后调用）。 */
    public void invalidateAll() {
        cache.invalidateAll();
    }

    // ------------------------------------------------------------------
    // 查询入口
    // ------------------------------------------------------------------

    /** 默认时间窗（最近 30 天）、不过滤、不分页。 */
    public AnalysisResult query(TrainingPlan plan, AnalysisView view) {
        return query(plan, view, AnalysisWindow.last30Days(), AnalysisFilter.none(), AnalysisPaging.none());
    }

    /** 指定时间窗、不过滤、不分页。 */
    public AnalysisResult query(TrainingPlan plan, AnalysisView view, AnalysisWindow window) {
        return query(plan, view, window, AnalysisFilter.none(), AnalysisPaging.none());
    }

    /** 指定时间窗与过滤、不分页。 */
    public AnalysisResult query(TrainingPlan plan, AnalysisView view, AnalysisWindow window,
                                AnalysisFilter filter) {
        return query(plan, view, window, filter, AnalysisPaging.none());
    }

    /**
     * 五视图统一查询（核心入口）。
     *
     * @param plan   当前训练计划（取名称/计划 uuid；训练数据每次都从数据源按 DB 现状重新读取）
     * @param view   分析视图
     * @param window 时间窗（null = 最近 30 天）
     * @param filter 过滤条件（null = 不过滤）
     * @param paging 分页（null = 不分页）
     * @return 统一结果；无数据时 series 为空/空序列且 dataCompleteness=INSUFFICIENT
     * @throws IllegalArgumentException 参数非法（计划/视图为空、时间窗非法等）
     */
    public AnalysisResult query(TrainingPlan plan, AnalysisView view, AnalysisWindow window,
                                AnalysisFilter filter, AnalysisPaging paging) {
        if (plan == null || plan.getName() == null || plan.getName().isBlank()) {
            throw new IllegalArgumentException("分析查询需要非空的训练计划（用于定位训练数据）");
        }
        if (view == null) {
            throw new IllegalArgumentException("分析视图不能为空");
        }
        AnalysisWindow requestedWindow = window == null ? AnalysisWindow.last30Days() : window;
        AnalysisFilter effectiveFilter = filter == null ? AnalysisFilter.none() : filter;
        AnalysisPaging effectivePaging = paging == null ? AnalysisPaging.none() : paging;
        LocalDate today = LocalDate.now(clock);
        Instant now = clock.instant();
        AnalysisWindow.Resolved resolved = requestedWindow.resolve(today);
        AnalysisFingerprint fingerprint = dataSource.fingerprint(plan.getName(), plan.getUuid());
        AnalysisCache.Key key = new AnalysisCache.Key(view, resolved.spec(), resolved.start(),
                resolved.end(), effectiveFilter.cacheKey(), effectivePaging.cacheKey(),
                fingerprint.dataVersion(), plan.getName(), plan.getUuid(), options.cacheKey());
        AnalysisResult cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        AnalysisContext ctx = new AnalysisContext(dataSource, plan, resolved, effectiveFilter, options,
                metaPort(), fingerprint, today, now, zone);
        AnalysisSupport.ViewBuildResult built = switch (view) {
            case BODY -> BodyViewBuilder.build(ctx);
            case STRENGTH -> StrengthViewBuilder.build(ctx);
            case MUSCLE_VOLUME -> MuscleVolumeViewBuilder.build(ctx);
            case LOAD_RECOVERY -> LoadRecoveryViewBuilder.build(ctx);
            case CYCLE_REVIEW -> CycleReviewViewBuilder.build(ctx);
        };
        List<String> warnings = new ArrayList<>(ctx.warnings());
        Paged paged = applyPaging(built, effectivePaging, warnings);
        DataCompleteness overall = AnalysisSupport.overallCompleteness(paged.series);
        AnalysisResult result = new AnalysisResult(view, requestedWindow, resolved, effectiveFilter,
                paged.series, paged.sections, warnings, overall, fingerprint.dataVersion(),
                built.coverage(), paged.page, ctx.datasetVersion(), ALGORITHM_VERSION, now);
        cache.put(key, result);
        return result;
    }

    private ExerciseMetaPort metaPort() {
        ExerciseMetaPort resolved = resolvedMetaPort;
        if (resolved == null) {
            synchronized (this) {
                if (resolvedMetaPort == null) {
                    resolvedMetaPort = metaPortOverride != null ? metaPortOverride : dataSource.exerciseMetaPort();
                }
                resolved = resolvedMetaPort;
            }
        }
        return resolved;
    }

    // ------------------------------------------------------------------
    // 分页
    // ------------------------------------------------------------------

    private record Paged(List<AnalysisSeries> series, List<AnalysisSection> sections, AnalysisPage page) {
    }

    /**
     * 分页轴：序列点日期 ∪ 带日期明细行日期，升序去重；按页裁剪序列点与明细行。
     * 平滑/聚合在分页前用完整窗口计算，因此跨页趋势一致。
     */
    private static Paged applyPaging(AnalysisSupport.ViewBuildResult built, AnalysisPaging paging,
                                      List<String> warnings) {
        TreeSet<LocalDate> dateAxis = new TreeSet<>();
        for (AnalysisSeries series : built.series()) {
            for (AnalysisPoint point : series.points()) {
                dateAxis.add(point.date());
            }
        }
        for (AnalysisSection section : built.sections()) {
            for (AnalysisSection.Row row : section.rows()) {
                if (row.date() != null) {
                    dateAxis.add(row.date());
                }
            }
        }
        if (!paging.isPaged()) {
            return new Paged(built.series(), built.sections(), AnalysisPage.unpaged(dateAxis.size()));
        }
        AnalysisPage page = AnalysisPage.of(paging.offset(), paging.limit(), dateAxis.size());
        if (page.totalCount() == 0) {
            return new Paged(built.series(), built.sections(), page);
        }
        if (paging.offset() >= page.totalCount()) {
            warnings.add("分页 offset " + paging.offset() + " 超出日期轴总数 " + page.totalCount() + "：返回空页。");
        }
        Set<LocalDate> keep = new TreeSet<>();
        int index = 0;
        int end = page.offset() + page.returnedCount();
        for (LocalDate date : dateAxis) {
            if (index >= page.offset() && index < end) {
                keep.add(date);
            }
            index++;
        }
        List<AnalysisSeries> series = new ArrayList<>();
        for (AnalysisSeries item : built.series()) {
            series.add(item.slice(keep));
        }
        List<AnalysisSection> sections = new ArrayList<>();
        for (AnalysisSection section : built.sections()) {
            sections.add(section.slice(keep));
        }
        return new Paged(List.copyOf(series), List.copyOf(sections), page);
    }

    /** 结果中所有来源 id（去重、首次出现顺序），便于审计/下钻。 */
    public static Set<String> sourceIds(AnalysisResult result) {
        if (result == null) {
            return Set.of();
        }
        return new LinkedHashSet<>(result.allSourceIds());
    }
}
