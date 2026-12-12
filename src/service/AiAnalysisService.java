package service;

import model.TrainingPlan;
import util.AppPreferences;
import util.CredentialStore;
import util.LanguageManager;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 真 LLM 分析（由用户自行接入 OpenAI 兼容的 Chat Completions API）。
 *
 * <p>默认关闭：只有在「设置 → AI 分析」中开启并填写接口地址/模型后，
 * 界面才显示 AI 分析入口；数据仅发送到用户自己填写的 API。
 * 所有参数保存在本地 app_prefs.properties，不内置任何 Key、不经过第三方代理。
 */
public final class AiAnalysisService {

    public static final String KEY_ENABLED = "ai.enabled";
    public static final String KEY_ENDPOINT = "ai.endpoint";
    public static final String KEY_API_KEY = "ai.apiKey";
    public static final String KEY_MODEL = "ai.model";

    private final LanguageManager languageManager = LanguageManager.getInstance();

    /** 是否已在设置中开启并完成必要配置。 */
    public static boolean isConfigured() {
        return isConfigured(AppPreferences.getBoolean(KEY_ENABLED, false),
                AppPreferences.getString(KEY_ENDPOINT, ""),
                AppPreferences.getString(KEY_MODEL, ""));
    }

    /** 读取 API Key：优先系统凭据存储，兼容迁移旧偏好文件中的明文 Key。 */
    public static String loadApiKey() {
        String secure = CredentialStore.load();
        if (secure != null && !secure.isBlank()) {
            return secure;
        }
        String legacy = AppPreferences.getString(KEY_API_KEY, "");
        if (legacy != null && !legacy.isBlank()) {
            CredentialStore.save(legacy);
            AppPreferences.remove(KEY_API_KEY);
        }
        return legacy == null ? "" : legacy;
    }

    /** 纯函数版本，便于测试。 */
    static boolean isConfigured(boolean enabled, String endpoint, String model) {
        return enabled && endpoint != null && !endpoint.isBlank()
                && model != null && !model.isBlank();
    }

    /** 调用用户配置的 API 生成分析建议；失败抛 RuntimeException（由调用方提示）。 */
    public String generate(TrainingPlan plan) {
        if (!isConfigured()) {
            throw new IllegalStateException(languageManager.getString("message.ai.not.configured"));
        }
        String endpoint = AppPreferences.getString(KEY_ENDPOINT, "").trim();
        String model = AppPreferences.getString(KEY_MODEL, "").trim();
        String apiKey = loadApiKey();

        String prompt = buildPrompt(plan);
        String system = languageManager.getString("ai.system.prompt");
        String requestBody = buildRequestBody(model, system, prompt);

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(90))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody));
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey.trim());
        }
        try {
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("HTTP " + response.statusCode() + ": " + shorten(response.body()));
            }
            String content = extractContent(response.body());
            if (content == null || content.isBlank()) {
                throw new IllegalStateException(languageManager.getString("message.ai.empty.response"));
            }
            return languageManager.getString("ai.report.title") + "\n"
                    + String.join("", java.util.Collections.nCopies(43, "═")) + "\n"
                    + content.trim() + "\n";
        } catch (java.io.IOException e) {
            throw new IllegalStateException(languageManager.getString("message.ai.network.error") + " " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(languageManager.getString("message.ai.network.error"), e);
        }
    }

    /** 组装给模型的结构化训练数据与要求。 */
    String buildPrompt(TrainingPlan plan) {
        StringBuilder sb = new StringBuilder();
        boolean english = languageManager.getCurrentLanguage() == LanguageManager.Language.ENGLISH;
        if (english) {
            sb.append("You are a strength-training coach. Based on the user's local training data below, ")
              .append("give concise, practical advice in plain text: 1) a short summary of current status; ")
              .append("2) 3-5 prioritized suggestions (risk/fatigue first, then progress and muscle balance); ")
              .append("3) one thing to focus on next week. Do not invent data that is not present.\n\n");
        } else {
            sb.append("你是一名力量训练教练。请根据下面用户的本地训练数据，用简洁的中文给出：")
              .append("1）当前训练状态小结；2）3–5 条按优先级排序的建议（先风险/疲劳，再进步与肌群平衡）；")
              .append("3）下周最值得关注的一件事。不要编造数据中没有的信息。\n\n");
        }

        SmartCoachService coach = new SmartCoachService(
                new PlanScoringService(new VolumeCalculator(), new IntensityCalculator(), new FatigueEstimator(),
                        new InjuryRiskAnalyzer(new VolumeCalculator(), new IntensityCalculator(), new FatigueEstimator())),
                new ProgressAnalyzer(new IntensityCalculator(), new FatigueEstimator()),
                new FatigueEstimator(),
                new InjuryRiskAnalyzer(new VolumeCalculator(), new IntensityCalculator(), new FatigueEstimator()));
        sb.append(english ? "=== Weekly summary ===\n" : "=== 本周小结 ===\n");
        sb.append(coach.generateWeeklySummary(plan)).append("\n");

        sb.append(english ? "=== Recent sessions ===\n" : "=== 最近训练 ===\n");
        int count = 0;
        java.util.List<model.TrainingSession> sessions = new java.util.ArrayList<>(plan.getSessions());
        sessions.sort(java.util.Comparator.comparing(model.TrainingSession::getDate).reversed());
        for (model.TrainingSession session : sessions) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            if (count++ >= 8) {
                break;
            }
            sb.append(session.getDate()).append(": ");
            for (model.TrainingRecord record : session.getRecords()) {
                sb.append(record.getExercise().getName()).append("(");
                int sets = 0;
                for (model.TrainingSet set : record.getSets()) {
                    if (sets > 0) {
                        sb.append("/");
                    }
                    sb.append(util.Units.formatWeightCompact(set.getWeight())).append("kg×").append(set.getReps());
                    sets++;
                }
                sb.append(" RPE").append(String.format("%.0f", record.getRpe())).append(") ");
            }
            sb.append("\n");
        }
        sb.append("\n").append(english ? "=== Personal record count ===\n" : "=== 个人纪录 ===\n");
        sb.append(PersonalRecordService.prKeys(plan).size()).append("\n");
        return sb.toString();
    }

    /** 构造 OpenAI 兼容的 chat/completions 请求体。 */
    static String buildRequestBody(String model, String systemPrompt, String userPrompt) {
        return "{\"model\":" + quote(model)
                + ",\"temperature\":0.4,\"messages\":["
                + "{\"role\":\"system\",\"content\":" + quote(systemPrompt) + "},"
                + "{\"role\":\"user\",\"content\":" + quote(userPrompt) + "}]}";
    }

    /** 从响应 JSON 中提取 choices[0].message.content（支持常见转义）。 */
    static String extractContent(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            java.util.Map<String, Object> root = util.SimpleJson.asObject(util.SimpleJson.parse(json));
            java.util.List<Object> choices = util.SimpleJson.asArray(root.get("choices"));
            if (choices.isEmpty()) {
                return null;
            }
            java.util.Map<String, Object> first = util.SimpleJson.asObject(choices.get(0));
            java.util.Map<String, Object> message = util.SimpleJson.asObject(first.get("message"));
            Object content = message.get("content");
            if (content instanceof String text) {
                return text;
            }
            if (content instanceof java.util.List<?> parts) {
                StringBuilder sb = new StringBuilder();
                for (Object part : parts) {
                    java.util.Map<String, Object> item = util.SimpleJson.asObject(part);
                    String text = util.SimpleJson.string(item, "text");
                    if (!text.isBlank()) {
                        if (sb.length() > 0) {
                            sb.append('\n');
                        }
                        sb.append(text);
                    }
                }
                return sb.length() == 0 ? null : sb.toString();
            }
            return null;
        } catch (IllegalArgumentException e) {
            // 非标准/损坏的 JSON 视为空响应，避免正则回溯导致 StackOverflowError
            return null;
        }
    }

    public static String quote(String value) {
        return "\"" + escapeJson(value == null ? "" : value) + "\"";
    }

    static String escapeJson(String value) {
        StringBuilder sb = new StringBuilder();
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private static String unescape(String value) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '\\' || i + 1 >= value.length()) {
                sb.append(c);
                continue;
            }
            char next = value.charAt(++i);
            switch (next) {
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case '"' -> sb.append('"');
                case '\\' -> sb.append('\\');
                case 'u' -> {
                    if (i + 4 < value.length()) {
                        try {
                            sb.append((char) Integer.parseInt(value.substring(i + 1, i + 5), 16));
                            i += 4;
                        } catch (NumberFormatException e) {
                            sb.append("\\u");
                        }
                    } else {
                        sb.append("\\u");
                    }
                }
                default -> sb.append(next);
            }
        }
        return sb.toString();
    }

    private static String shorten(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= 300 ? trimmed : trimmed.substring(0, 300) + "…";
    }
}
