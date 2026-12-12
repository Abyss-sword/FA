package e2e.support;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import util.SimpleJson;

/**
 * 读取真实 MailHog（本地 SMTP 捕获）中的邮件，提取 Keycloak 邮件里的操作链接。
 *
 * <p>Keycloak 默认把邮件正文编码为 quoted-printable，MailHog v2 API 返回原始正文。
 * 这里先做 JSON 解析，再还原 quoted-printable 软换行与 =XX 转义，最后提取 URL；
 * 不打印正文、链接（链接含一次性令牌）、收件人或任何其它敏感值。</p>
 */
public final class MailHogMailbox {

    private static final Pattern URL = Pattern.compile("https?://[^\\s\"'<>\\\\]+");
    private final URI base;
    private final HttpClient http;
    private final Duration timeout;

    public MailHogMailbox(URI base) {
        this.base = base;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        this.timeout = Duration.ofSeconds(45);
    }

    /**
     * 等待收件人为 {@code recipient}、正文包含 {@code linkFragment} 的邮件，返回解码后的链接。
     *
     * @throws IllegalStateException 超时未收到
     */
    public String awaitLink(String recipient, String linkFragment) {
        return awaitLink(recipient, linkFragment, null);
    }

    /** 同时按主题片段过滤，避免取到同收件人更早的一次性链接（例如旧的验证邮件）。 */
    public String awaitLink(String recipient, String linkFragment, String subjectFragment) {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            try {
                String link = findLink(recipient, linkFragment, subjectFragment);
                if (link != null) {
                    return link;
                }
            } catch (RuntimeException ignored) {
                // MailHog 临时不可用：继续轮询。
            }
            sleep(400);
        }
        throw new IllegalStateException("等待 Keycloak 邮件超时（MailHog）");
    }

    /** 当前是否已存在目标邮件。 */
    public boolean hasLink(String recipient, String linkFragment) {
        try {
            return findLink(recipient, linkFragment, null) != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 统计发给指定收件人的邮件数量（用于证明真实邮件投递）。 */
    public int countFor(String recipient) {
        return fetchMessages(recipient).size();
    }

    private String findLink(String recipient, String linkFragment, String subjectFragment) {
        for (Map<String, Object> item : fetchMessages(recipient)) {
            if (subjectFragment != null && !subjectMatches(item, subjectFragment)) {
                continue;
            }
            Object content = item.get("Content");
            if (!(content instanceof Map<?, ?> contentMap)) {
                continue;
            }
            Object body = contentMap.get("Body");
            if (!(body instanceof String rawBody)) {
                continue;
            }
            String decoded = decodeQuotedPrintable(rawBody);
            Matcher matcher = URL.matcher(decoded);
            while (matcher.find()) {
                String url = htmlDecode(matcher.group());
                if (url.contains(linkFragment)) {
                    return url;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> fetchMessages(String recipient) {
        HttpResponse<String> response = send(base + "/api/v2/messages?limit=100");
        if (response.statusCode() != 200) {
            throw new IllegalStateException("MailHog 返回 HTTP " + response.statusCode());
        }
        Object parsed = SimpleJson.parse(response.body());
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IllegalStateException("MailHog 响应不是 JSON object");
        }
        Object items = root.get("items");
        if (!(items instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            Map<String, Object> message = (Map<String, Object>) map;
            if (matchesRecipient(message, recipient)) {
                result.add(message);
            }
        }
        return result;
    }

    private static boolean subjectMatches(Map<String, Object> message, String subjectFragment) {
        Object content = message.get("Content");
        if (!(content instanceof Map<?, ?> contentMap)) {
            return false;
        }
        Object headers = contentMap.get("Headers");
        if (!(headers instanceof Map<?, ?> headerMap)) {
            return false;
        }
        Object subject = headerMap.get("Subject");
        List<?> values = subject instanceof List<?> list ? list : (subject == null ? List.of() : List.of(subject));
        for (Object value : values) {
            if (String.valueOf(value).toLowerCase(Locale.ROOT)
                    .contains(subjectFragment.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesRecipient(Map<String, Object> message, String recipient) {
        Object content = message.get("Content");
        if (!(content instanceof Map<?, ?> contentMap)) {
            return false;
        }
        Object headers = contentMap.get("Headers");
        if (!(headers instanceof Map<?, ?> headerMap)) {
            return false;
        }
        Object to = headerMap.get("To");
        List<?> values = to instanceof List<?> list ? list : (to == null ? List.of() : List.of(to));
        String expected = recipient.toLowerCase(Locale.ROOT);
        for (Object value : values) {
            String text = String.valueOf(value).toLowerCase(Locale.ROOT);
            if (text.contains(expected)) {
                return true;
            }
        }
        return false;
    }

    private HttpResponse<String> send(String url) {
        try {
            return http.send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法访问 MailHog", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("访问 MailHog 被中断", e);
        }
    }

    /** 还原 quoted-printable：软换行（=\r?\n）删除，=XX 还原为字节。 */
    static String decodeQuotedPrintable(String raw) {
        String withoutSoftBreaks = raw.replaceAll("=\\r?\\n", "");
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (int i = 0; i < withoutSoftBreaks.length(); i++) {
            char c = withoutSoftBreaks.charAt(i);
            if (c == '=' && i + 2 < withoutSoftBreaks.length()
                    && isHex(withoutSoftBreaks.charAt(i + 1))
                    && isHex(withoutSoftBreaks.charAt(i + 2))) {
                int value = Integer.parseInt(withoutSoftBreaks.substring(i + 1, i + 3), 16);
                out.write(value);
                i += 2;
            } else {
                out.write((byte) c);
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static String htmlDecode(String value) {
        return value.replace("&amp;", "&").replace("&#x2F;", "/").replace("&#47;", "/")
                .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待邮件被中断", e);
        }
    }
}
