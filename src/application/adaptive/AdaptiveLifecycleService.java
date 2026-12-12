package application.adaptive;

import model.TrainingPlan;
import service.PlannedWorkoutStore;
import storage.AdaptiveDecisionStorage;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * 应用内生命周期调度：基线补齐/过期重建、到期结果评估、目标进度刷新。
 *
 * <p>契约：任务按天幂等（同一天成功过的任务再触发直接跳过）、失败重试（同一次运行内有限重试，
 * 跨天再次尝试）、可取消（句柄 cancel 后线程停止、未开始任务标记 CANCELED）、可观测
 * （adaptive_task_run 持久化状态/次数/错误）。调度线程必须是 daemon，不阻塞 UI。</p>
 */
public final class AdaptiveLifecycleService {

    public static final String TASK_BASELINE_REFRESH = "baseline_refresh";
    public static final String TASK_OUTCOME_DUE = "outcome_due";
    public static final String TASK_GOAL_PROGRESS = "goal_progress_refresh";

    private static final int DEFAULT_MAX_ATTEMPTS = 2;

    private final AdaptiveDecisionService decisions;
    private final AdaptiveDecisionStorage storage;
    private final int maxAttempts;

    public AdaptiveLifecycleService() {
        this(new AdaptiveDecisionService(), new AdaptiveDecisionStorage(), DEFAULT_MAX_ATTEMPTS);
    }

    public AdaptiveLifecycleService(AdaptiveDecisionService decisions) {
        this(decisions, new AdaptiveDecisionStorage(), DEFAULT_MAX_ATTEMPTS);
    }

    public AdaptiveLifecycleService(AdaptiveDecisionService decisions, AdaptiveDecisionStorage storage,
                                    int maxAttempts) {
        this.decisions = decisions == null ? new AdaptiveDecisionService() : decisions;
        this.storage = storage == null ? new AdaptiveDecisionStorage() : storage;
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    /** 内置任务接口（测试可注入假任务）。 */
    public interface LifecycleTask {
        String key();

        default boolean dailyIdempotent() {
            return true;
        }

        String run(TaskContext context) throws Exception;
    }

    /** 任务上下文（只暴露只读输入）。 */
    public record TaskContext(String profileId, TrainingPlan plan,
                              List<PlannedWorkoutStore.ScheduledWorkout> schedule,
                              LocalDate today, AtomicBoolean canceled) {
        public TaskContext {
            profileId = profileId == null ? "default" : profileId;
            schedule = schedule == null ? List.of() : List.copyOf(schedule);
            today = today == null ? LocalDate.now() : today;
            canceled = canceled == null ? new AtomicBoolean(false) : canceled;
        }
    }

    public record TaskResult(String taskKey, String status, boolean success, int attempts,
                             String detail) {
        public static final String SUCCESS = "SUCCESS";
        public static final String FAILED = "FAILED";
        public static final String SKIPPED = "SKIPPED";
        public static final String CANCELED = "CANCELED";

        public TaskResult {
            taskKey = taskKey == null ? "" : taskKey;
            status = status == null ? FAILED : status;
            detail = detail == null ? "" : detail;
        }
    }

    public List<TaskResult> runOnce(String profileId, TrainingPlan plan, LocalDate today) {
        return runOnce(profileId, plan, List.of(), today);
    }

    /** 运行全部内置任务一次；同一天已成功的任务跳过。 */
    public List<TaskResult> runOnce(String profileId, TrainingPlan plan,
                                    List<PlannedWorkoutStore.ScheduledWorkout> schedule, LocalDate today) {
        TaskContext context = new TaskContext(profileId, plan, schedule, today, new AtomicBoolean(false));
        return runTasks(context, builtInTasks(), false);
    }

    /** 强制运行（忽略当日幂等），用于用户点击“立即评估”。 */
    public List<TaskResult> runNow(String profileId, TrainingPlan plan,
                                   List<PlannedWorkoutStore.ScheduledWorkout> schedule, LocalDate today) {
        TaskContext context = new TaskContext(profileId, plan, schedule, today, new AtomicBoolean(false));
        return runTasks(context, builtInTasks(), true);
    }

    /** 通用运行入口（测试注入假任务）。 */
    public List<TaskResult> runTasks(TaskContext context, List<LifecycleTask> tasks, boolean force) {
        List<TaskResult> results = new ArrayList<>();
        for (LifecycleTask task : tasks == null ? List.<LifecycleTask>of() : tasks) {
            if (context.canceled().get()) {
                results.add(new TaskResult(task.key(), TaskResult.CANCELED, false, 0, "已取消"));
                continue;
            }
            results.add(runTask(context, task, force));
        }
        return results;
    }

    private TaskResult runTask(TaskContext context, LifecycleTask task, boolean force) {
        String key = task.key();
        if (key == null || key.isBlank()) {
            return new TaskResult("", TaskResult.FAILED, false, 0, "任务 key 为空");
        }
        AdaptiveTaskRun previous = storage.taskRun(key).orElse(null);
        String todayIso = context.today().toString();
        if (!force && task.dailyIdempotent() && previous != null
                && AdaptiveTaskRun.SUCCESS.equals(previous.status())
                && sameBusinessDay(previous.lastSuccessAt(), context.today())) {
            return new TaskResult(key, TaskResult.SKIPPED, true,
                    previous.attempts(), "当日已成功执行，跳过");
        }
        int attempts = previous == null ? 0 : previous.attempts();
        String lastError = null;
        String detail = "";
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            if (context.canceled().get()) {
                save(context, key, AdaptiveTaskRun.CANCELED, attempts, lastError,
                        "{\"canceled\":true}");
                return new TaskResult(key, TaskResult.CANCELED, false, attempts, "已取消");
            }
            attempts++;
            storage.saveTaskRun(AdaptiveTaskRun.started(key, context.profileId(), attempts));
            try {
                detail = task.run(context);
                storage.saveTaskRun(new AdaptiveTaskRun(key, context.profileId(),
                        AdaptiveTaskRun.SUCCESS, attempts, Instant.now().toString(),
                        Instant.now().toString(), Instant.now().toString(), null,
                        "{\"detail\":\"" + escape(detail) + "\"}"));
                return new TaskResult(key, TaskResult.SUCCESS, true, attempts, detail);
            } catch (Exception e) {
                lastError = e.getClass().getSimpleName() + ": " + (e.getMessage() == null
                        ? "" : e.getMessage());
            }
        }
        save(context, key, AdaptiveTaskRun.FAILED, attempts, lastError, "{}");
        return new TaskResult(key, TaskResult.FAILED, false, attempts,
                lastError == null ? "执行失败" : lastError);
    }

    /** 幂等按业务时区（系统默认时区）的本地日期判断，不能直接比较 UTC Instant 字符串。 */
    private static boolean sameBusinessDay(String lastSuccessAt, LocalDate today) {
        if (lastSuccessAt == null || today == null) {
            return false;
        }
        try {
            return Instant.parse(lastSuccessAt).atZone(ZoneId.systemDefault()).toLocalDate()
                    .equals(today);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void save(TaskContext context, String key, String status, int attempts, String error,
                      String detail) {
        storage.saveTaskRun(new AdaptiveTaskRun(key, context.profileId(), status, attempts,
                Instant.now().toString(), Instant.now().toString(), null, error, detail));
    }

    // ------------------------------------------------------------------
    // 内置任务
    // ------------------------------------------------------------------

    private List<LifecycleTask> builtInTasks() {
        List<LifecycleTask> tasks = new ArrayList<>();
        tasks.add(new LifecycleTask() {
            @Override
            public String key() {
                return TASK_BASELINE_REFRESH;
            }

            @Override
            public String run(TaskContext context) {
                GoalState goal = decisions.activeGoal(context.profileId()).orElse(null);
                if (goal == null) {
                    return "无 ACTIVE 目标，跳过基线";
                }
                var latest = decisions.latestBaseline(goal);
                if (latest.isEmpty() || decisions.isExpired(latest.get(), context.today())) {
                    var generated = decisions.generateBaseline(goal, context.plan(),
                            context.schedule(), context.today());
                    return generated.isPresent()
                            ? "已生成基线 " + generated.get().id()
                            : "基线仍不可用（观测不足），不伪造值";
                }
                return "基线有效，无需重建";
            }
        });
        tasks.add(new LifecycleTask() {
            @Override
            public String key() {
                return TASK_OUTCOME_DUE;
            }

            @Override
            public String run(TaskContext context) {
                int evaluated = decisions.evaluateDueOutcomes(context.profileId(), context.plan(),
                        context.schedule(), context.today()).size();
                return "到期结果评估 " + evaluated + " 条";
            }
        });
        tasks.add(new LifecycleTask() {
            @Override
            public String key() {
                return TASK_GOAL_PROGRESS;
            }

            @Override
            public String run(TaskContext context) {
                GoalState goal = decisions.activeGoal(context.profileId()).orElse(null);
                if (goal == null) {
                    return "无 ACTIVE 目标，跳过进度刷新";
                }
                GoalProgress progress = decisions.refreshGoalProgress(goal, context.plan(),
                        context.schedule(), context.today());
                return "目标进度 " + progress.achievementState() + "（当前 "
                        + progress.currentValue() + " " + progress.metricUnit() + "）";
            }
        });
        return tasks;
    }

    // ------------------------------------------------------------------
    // 调度句柄
    // ------------------------------------------------------------------

    /** 启动应用内调度；返回可取消句柄。线程为 daemon，不阻塞 UI。 */
    public LifecycleHandle start(String profileId, Supplier<TrainingPlan> planSupplier,
                                 Supplier<List<PlannedWorkoutStore.ScheduledWorkout>> scheduleSupplier,
                                 Duration interval) {
        return new LifecycleHandle(profileId, planSupplier, scheduleSupplier,
                interval == null ? Duration.ofHours(6) : interval);
    }

    public final class LifecycleHandle {
        private final String profileId;
        private final Supplier<TrainingPlan> planSupplier;
        private final Supplier<List<PlannedWorkoutStore.ScheduledWorkout>> scheduleSupplier;
        private final long intervalMillis;
        private final ScheduledExecutorService executor;
        private final AtomicBoolean canceled = new AtomicBoolean(false);
        private volatile ScheduledFuture<?> future;
        private volatile List<TaskResult> lastResults = List.of();
        private volatile int completedRuns;

        private LifecycleHandle(String profileId, Supplier<TrainingPlan> planSupplier,
                                Supplier<List<PlannedWorkoutStore.ScheduledWorkout>> scheduleSupplier,
                                Duration interval) {
            this.profileId = profileId == null ? "default" : profileId;
            this.planSupplier = planSupplier == null ? () -> null : planSupplier;
            this.scheduleSupplier = scheduleSupplier == null ? List::of : scheduleSupplier;
            this.intervalMillis = Math.max(1_000L, interval.toMillis());
            this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "adaptive-lifecycle");
                thread.setDaemon(true);
                return thread;
            });
            this.future = executor.scheduleWithFixedDelay(this::tick, 0, intervalMillis,
                    TimeUnit.MILLISECONDS);
        }

        private void tick() {
            if (canceled.get()) {
                return;
            }
            try {
                TrainingPlan plan = planSupplier.get();
                lastResults = runOnce(profileId, plan, scheduleSupplier.get(), LocalDate.now());
                completedRuns++;
            } catch (RuntimeException e) {
                lastResults = List.of(new TaskResult("lifecycle", TaskResult.FAILED, false, 1,
                        e.getClass().getSimpleName() + ": " + e.getMessage()));
            }
        }

        public void cancel() {
            if (canceled.compareAndSet(false, true)) {
                if (future != null) {
                    future.cancel(false);
                }
                executor.shutdownNow();
            }
        }

        public boolean canceled() {
            return canceled.get();
        }

        public int completedRuns() {
            return completedRuns;
        }

        public List<TaskResult> lastResults() {
            return List.copyOf(lastResults);
        }

        /** 同步触发一次（用户点击/页面进入）；取消后不执行。 */
        public List<TaskResult> runOnceNow() {
            if (canceled.get()) {
                return List.of();
            }
            TrainingPlan plan = planSupplier.get();
            lastResults = runOnce(profileId, plan, scheduleSupplier.get(), LocalDate.now());
            completedRuns++;
            return lastResults;
        }

        /** 测试/退出用：等待当前任务完成（最多 timeout）。 */
        public boolean awaitIdle(Duration timeout) {
            long deadline = System.currentTimeMillis() + Math.max(1, timeout.toMillis());
            while (System.currentTimeMillis() < deadline) {
                if (executor.isShutdown() || completedRuns > 0) {
                    return true;
                }
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return false;
        }
    }

    /** 任务运行记录（供 UI/测试读取）。 */
    public List<AdaptiveTaskRun> taskRuns(String profileId) {
        return storage.taskRuns(profileId);
    }

    private static String escape(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
