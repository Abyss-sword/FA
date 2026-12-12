/**
 * FitnessAnalyzer 3.0 · M3 营养与周报算法（ALG-04 / ALG-05）。
 *
 * <p>本包是纯计算/决策层：不访问数据库、不做 UI、不引入 LLM 或新依赖。
 * 输入由调用方从 model/storage 读取后以 record 传入；输出携带算法版本、来源、
 * 数据充分度、警告码与不确定性，供 UI、周报与审计集成。</p>
 *
 * <h2>ALG-04 动态营养</h2>
 * <ul>
 *   <li>{@link intelligence.nutrition.DynamicNutritionService}：评估入口（冷启动 / TDEE 更新 / 保持 / 暂停 / 转介）。</li>
 *   <li>{@link intelligence.nutrition.TdeeEstimator}：21–28 日窗口 TDEE 候选、门槛与异常检查。</li>
 *   <li>{@link intelligence.nutrition.WeightSmoother}：7 日中位数/均值/EMA 与稳健趋势（Theil–Sen）。</li>
 *   <li>{@link intelligence.nutrition.MacroTargetCalculator}：宏量分配与热量一致性检查。</li>
 * </ul>
 *
 * <h2>ALG-05 周报与个人基线</h2>
 * <ul>
 *   <li>{@link intelligence.nutrition.WeeklyReviewService}：自然周/滚动 7 日结构化周报。</li>
 *   <li>{@link intelligence.nutrition.PersonalBaselineService}：按指标维护近 4–8 周中位数/分布/充分度（内存）。</li>
 *   <li>{@link intelligence.nutrition.CycleReviewService}：计划快照与真实表现的周期复盘。</li>
 *   <li>{@link intelligence.nutrition.PlanSnapshotAdapter}：只读适配 M2 处方 JSON（不访问数据库）。</li>
 * </ul>
 *
 * <h2>诚实化约束</h2>
 * <ul>
 *   <li>缺失/不可计算一律用 null 或显式警告码，绝不用 0 冒充；</li>
 *   <li>k=7700 kcal/kg、活动系数、体重×30 是工程启发式，输出必须带不确定性说明；</li>
 *   <li>数据不足时保持当前目标或显式 INSUFFICIENT，不硬算；</li>
 *   <li>未成年人/孕期/医疗/进食障碍情境不自动开减脂处方，必要时转介；</li>
 *   <li>未采纳建议不归因为失败；周报只统计窗口内数据，不拿全历史评分冒充本周。</li>
 * </ul>
 *
 * <p>所有版本号与阈值集中在 {@link intelligence.nutrition.NutritionAlgorithmVersion}，
 * 稳定质量标记/建议码集中在 {@link intelligence.nutrition.NutritionFlags}。</p>
 */
package intelligence.nutrition;
