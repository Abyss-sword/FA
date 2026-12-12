package service;

import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import storage.DietStorage;
import util.AppPreferences;
import util.LanguageManager;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * AI 教练对话：把训练/饮食上下文与历史对话发给用户自配的 OpenAI 兼容接口。
 */
public final class AiChatService {

    private final LanguageManager languageManager = LanguageManager.getInstance();

    public String chat(TrainingPlan plan, List<AiChatStore.Message> history, String userMessage) {
        return chat(plan, history, userMessage, null);
    }

    public String chat(TrainingPlan plan, List<AiChatStore.Message> history, String userMessage,
                       File imageFile) {
        if (!AiAnalysisService.isConfigured()) {
            throw new IllegalStateException(languageManager.getString("message.ai.not.configured"));
        }
        String endpoint = AppPreferences.getString(AiAnalysisService.KEY_ENDPOINT, "").trim();
        String model = AppPreferences.getString(AiAnalysisService.KEY_MODEL, "").trim();
        String apiKey = AiAnalysisService.loadApiKey();

        StringBuilder messages = new StringBuilder();
        messages.append("{\"role\":\"system\",\"content\":")
                .append(AiAnalysisService.quote(languageManager.getString("ai.chat.system")
                        + "\n\n" + agentProtocol()))
                .append("},");
        messages.append("{\"role\":\"system\",\"content\":")
                .append(AiAnalysisService.quote(buildContext(plan)))
                .append("}");
        if (history != null) {
            int start = Math.max(0, history.size() - 16);
            for (int i = start; i < history.size(); i++) {
                AiChatStore.Message message = history.get(i);
                if (message.content() == null || message.content().isBlank()) {
                    continue;
                }
                messages.append(",{\"role\":\"").append("assistant".equals(message.role()) ? "assistant" : "user")
                        .append("\",\"content\":")
                        .append(AiAnalysisService.quote(message.content()))
                        .append("}");
            }
        }
        messages.append(",{\"role\":\"user\",\"content\":")
                .append(userContent(userMessage, imageFile)).append("}");

        return execute(messages.toString(), model, endpoint, apiKey);
    }

    /**
     * 发送「调用方已构建好」的对话：仅包含 history 与 preparedUserContent，不追加隐藏上下文。
     *
     * <p>供 Agent 网关在用户已授权外发预览后使用，保证预览文本与实际发送内容一致。</p>
     */
    public String chatPrepared(List<AiChatStore.Message> history, String preparedUserContent) {
        return chatPrepared(history, preparedUserContent, null);
    }

    /** 已构建对话 + 可选图片（视觉模型）；图片只来自用户主动选择，不读取其他文件。 */
    public String chatPrepared(List<AiChatStore.Message> history, String preparedUserContent,
                               File imageFile) {
        if (!AiAnalysisService.isConfigured()) {
            throw new IllegalStateException(languageManager.getString("message.ai.not.configured"));
        }
        String endpoint = AppPreferences.getString(AiAnalysisService.KEY_ENDPOINT, "").trim();
        String model = AppPreferences.getString(AiAnalysisService.KEY_MODEL, "").trim();
        String apiKey = AiAnalysisService.loadApiKey();
        StringBuilder messages = new StringBuilder();
        boolean first = true;
        if (history != null) {
            for (AiChatStore.Message message : history) {
                if (message == null || message.content() == null || message.content().isBlank()) {
                    continue;
                }
                if (!first) {
                    messages.append(',');
                }
                first = false;
                messages.append("{\"role\":\"")
                        .append("assistant".equals(message.role()) ? "assistant" : "user")
                        .append("\",\"content\":")
                        .append(AiAnalysisService.quote(message.content()))
                        .append('}');
            }
        }
        if (!first) {
            messages.append(',');
        }
        messages.append("{\"role\":\"user\",\"content\":")
                .append(userContent(preparedUserContent == null ? "" : preparedUserContent,
                        imageFile)).append('}');
        return execute(messages.toString(), model, endpoint, apiKey);
    }

    private String execute(String messagesJson, String model, String endpoint, String apiKey) {
        String body = "{\"model\":" + AiAnalysisService.quote(model)
                + ",\"temperature\":0.6,\"messages\":[" + messagesJson + "]}";

        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey.trim());
        }
        try {
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("HTTP " + response.statusCode());
            }
            String content = AiAnalysisService.extractContent(response.body());
            if (content == null || content.isBlank()) {
                throw new IllegalStateException(languageManager.getString("message.ai.empty.response"));
            }
            return content.trim();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(languageManager.getString("message.ai.network.error")
                    + " " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(languageManager.getString("message.ai.network.error"), e);
        }
    }

    /** 操作协议：让模型在正常回答后附带可执行的 JSON 动作块。 */
    private String agentProtocol() {
        return """
                [APP ACTIONS]
                You can operate the FitnessAnalyzer desktop app. When the user explicitly asks you to create/modify data
                (training plan, diet log, training log) or open an app feature, answer normally in the user's language,
                then append exactly ONE fenced json code block:
                ```json
                {"actions":[...]}
                ```
                Available actions:
                - {"type":"create_week_plan","goal":"MUSCLE_GAIN|FAT_LOSS|STRENGTH","days":2-6,"experience":"BEGINNER|INTERMEDIATE","start_date":"YYYY-MM-DD","plan":[{"date":"YYYY-MM-DD","focus":"push","exercises":[{"name":"卧推","sets":3,"reps":8,"weight":60,"rpe":8}]}]}
                The user edits the training plan. You only arrange the training schedule (which date, which of THEIR exercises).
                Use ONLY exercise names listed under the current training plan. Never invent exercises and never ask the app to add exercises.
                Start from the saved 计划组 (sets, reps, weight, RPE). You may change weight using recent training logs.
                The "plan" array is the schedule and MUST exactly match the schedule you describe in the reply text.
                Each exercise MUST include sets, reps, weight in kg (use 0 for bodyweight) and rpe.
                If the training plan has no exercises, do not emit create_week_plan; tell the user to edit the training plan first.
                If the user says tomorrow, set each date accordingly; otherwise start tomorrow or the requested date.
                - {"type":"record_diet","date":"YYYY-MM-DD","food":"food name","calories":0,"protein":0,"carbs":0,"fat":0}
                - {"type":"plan_diet","date":"YYYY-MM-DD","meal":"breakfast|lunch|dinner|snack","food":"food name","calories":0,"protein":0,"carbs":0,"fat":0}
                When the user asks to arrange diet/meals (e.g. based on their training plan), use plan_diet for each meal and
                DO NOT emit create_week_plan. Use the training plan and scheduled workouts in the context to choose meals.
                Never claim you edited the training plan. create_week_plan only writes the schedule.
                - {"type":"record_training","date":"YYYY-MM-DD","exercise":"name","sets":[{"weight":80,"reps":8}],"rpe":8}
                - {"type":"open_feature","feature":"plan|weekly_plan|calendar|diet|trends|settings|recycle|backup"}
                If the user asks to open or view the training plan, use feature "plan" (switch to the Training Plan tab),
                never "calendar". Set start_date from the user's request (e.g. tomorrow) or tomorrow by default.
                Today is %s. For a food photo, estimate nutrition and emit record_diet with today's date.
                Only emit actions when the user clearly asks you to perform them. Do not put extra prose inside the json block.
                """.formatted(LocalDate.now());
    }

    /** 文本或图文（data URL）形式的 user content。 */
    private String userContent(String userMessage, File imageFile) {
        if (imageFile == null) {
            return AiAnalysisService.quote(userMessage);
        }
        String text = userMessage == null ? "" : userMessage;
        return "[{\"type\":\"text\",\"text\":" + AiAnalysisService.quote(text)
                + "},{\"type\":\"image_url\",\"image_url\":{\"url\":"
                + AiAnalysisService.quote(toDataUrl(imageFile)) + "}}]";
    }

    /** 图片压缩为最长边 1024 的 JPEG，再转 data URL，避免请求体过大。 */
    private String toDataUrl(File imageFile) {
        try {
            BufferedImage source = ImageIO.read(imageFile);
            if (source == null) {
                throw new IllegalStateException("unsupported image: " + imageFile.getName());
            }
            int max = 1024;
            int width = source.getWidth();
            int height = source.getHeight();
            double scale = Math.min(1.0, Math.min((double) max / width, (double) max / height));
            int targetWidth = Math.max(1, (int) Math.round(width * scale));
            int targetHeight = Math.max(1, (int) Math.round(height * scale));
            BufferedImage rgb = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D graphics = rgb.createGraphics();
            graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
            graphics.dispose();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            ImageIO.write(rgb, "jpg", output);
            return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(output.toByteArray());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("image read failed: " + e.getMessage(), e);
        }
    }

    private String buildContext(TrainingPlan plan) {
        StringBuilder sb = new StringBuilder();
        sb.append(languageManager.getString("ai.chat.context.intro")).append("\n");
        sb.append(languageManager.getString("ai.chat.context.today")).append(": ")
                .append(LocalDate.now()).append("\n\n");

        sb.append(languageManager.getString("ai.chat.context.plan")).append("\n");
        if (plan != null) {
            sb.append("- ").append(plan.getName()).append("\n");
            String exercises = PlanContextFormatter.formatExercises(plan);
            if (exercises.isBlank()) {
                sb.append(languageManager.getString("ai.chat.context.no.plan")).append("\n");
            } else {
                sb.append(exercises);
            }
        } else {
            sb.append(languageManager.getString("ai.chat.context.no.plan")).append("\n");
        }

        sb.append("\n").append(languageManager.getString("ai.chat.context.schedule")).append("\n");
        int scheduled = 0;
        if (plan != null) {
            LocalDate scheduleFrom = LocalDate.now().minusDays(1);
            for (PlannedWorkoutStore.PlannedWorkout workout : PlannedWorkoutStore.load(plan)) {
                if (workout.date().isBefore(scheduleFrom)) {
                    continue;
                }
                scheduled++;
                sb.append("- ").append(workout.date()).append(' ').append(workout.focus()).append(": ");
                int exerciseCount = 0;
                for (PlannedWorkoutStore.PlannedExercise exercise : workout.exercises()) {
                    if (exerciseCount++ > 0) {
                        sb.append(" / ");
                    }
                    sb.append(exercise.name()).append(' ').append(exercise.sets()).append('x')
                            .append(exercise.reps());
                    if (exercise.weight() > 0) {
                        sb.append("@").append(String.format(java.util.Locale.ROOT, "%.0f", exercise.weight()))
                                .append("kg");
                    }
                }
                sb.append("\n");
            }
        }
        if (scheduled == 0) {
            sb.append(languageManager.getString("ai.chat.context.no.schedule")).append("\n");
        }

        sb.append("\n").append(languageManager.getString("ai.chat.context.training")).append("\n");
        LocalDate from = LocalDate.now().minusDays(14);
        int sessions = 0;
        if (plan != null) {
            for (TrainingSession session : plan.getSessions()) {
                if (session == null || session.isEmpty() || session.getDate().isBefore(from)) {
                    continue;
                }
                sessions++;
                sb.append("- ").append(session.getDate()).append(": ");
                for (TrainingRecord record : session.getRecords()) {
                    sb.append(record.getExercise().getName()).append("(");
                    int sets = 0;
                    for (TrainingSet set : record.getSets()) {
                        if (sets++ > 0) {
                            sb.append("/");
                        }
                        sb.append(util.Units.formatWeightCompact(set.getWeight())).append("kg×").append(set.getReps());
                    }
                    sb.append(" RPE").append(String.format("%.0f", record.getRpe())).append(") ");
                }
                sb.append("\n");
            }
        }
        if (sessions == 0) {
            sb.append(languageManager.getString("ai.chat.context.no.training")).append("\n");
        }

        sb.append("\n").append(languageManager.getString("ai.chat.context.diet")).append("\n");
        try {
            LocalDate dietFrom = LocalDate.now().minusDays(6);
            List<model.DietEntry> entries = new DietStorage().entriesBetween(dietFrom, LocalDate.now());
            if (entries.isEmpty()) {
                sb.append(languageManager.getString("ai.chat.context.no.diet")).append("\n");
            } else {
                double calories = 0, protein = 0, carbs = 0, fat = 0;
                for (model.DietEntry entry : entries) {
                    calories += entry.calories();
                    protein += entry.protein();
                    carbs += entry.carbs();
                    fat += entry.fat();
                }
                sb.append(String.format(languageManager.getString("ai.chat.context.diet.summary"),
                        String.format("%.0f", calories), String.format("%.0f", protein),
                        String.format("%.0f", carbs), String.format("%.0f", fat))).append("\n");
            }
        } catch (RuntimeException ex) {
            sb.append(languageManager.getString("ai.chat.context.no.diet")).append("\n");
        }

        sb.append("\n").append(languageManager.getString("ai.chat.context.commands")).append("\n");
        return sb.toString();
    }
}
