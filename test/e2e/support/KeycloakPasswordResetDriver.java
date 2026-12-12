package e2e.support;

import application.cloud.oidc.OidcSettings;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 真实 Keycloak “忘记密码”驱动：登录页 → 重置密码页 → MailHog 邮件链接 →
 * required-action 更新密码表单。仅测试使用，异常信息不含密码/链接/令牌。
 */
public final class KeycloakPasswordResetDriver {

    private static final Pattern FORM_TAG = Pattern.compile("(?is)<form\\b[^>]*>");
    private static final Pattern INPUT_TAG = Pattern.compile("(?is)<input\\b[^>]*>");
    private static final Pattern LINK_TAG = Pattern.compile("(?is)<a\\b[^>]*>");
    private static final Pattern TITLE_TAG = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");

    private final OidcSettings settings;
    private final MailHogMailbox mailbox;
    private final HttpClient httpClient;
    private final Map<String, String> cookies = new java.util.concurrent.ConcurrentHashMap<>();

    public KeycloakPasswordResetDriver(OidcSettings settings, MailHogMailbox mailbox) {
        this.settings = settings;
        this.mailbox = mailbox;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** 完成一次真实密码重置（不打印旧/新密码）。 */
    public void resetPassword(String email, String username, String newPassword) {
        Page page = followRedirects(get(loginEntryUri()), 8);
        String resetHref = resetLink(page.body());
        if (resetHref == null) {
            // 登录页偶发没有直接链接：直接访问 reset-credentials 端点。
            page = followRedirects(get(URI.create(settings.issuer()
                    + "/login-actions/reset-credentials?client_id="
                    + enc(settings.clientId()))), 8);
            resetHref = null;
        } else {
            page = followRedirects(get(page.uri().resolve(htmlDecode(resetHref))), 8);
        }
        String action = formAction(page.body(), "kc-reset-password-form");
        if (action == null) {
            throw error("Keycloak 重置密码页缺少表单（" + title(page.body()) + "）");
        }
        Map<String, String> form = hiddenInputs(page.body(), "kc-reset-password-form");
        putIfFormAccepts(page.body(), form, "username", username);
        putIfFormAccepts(page.body(), form, "email", email);
        page = followRedirects(post(page.uri().resolve(htmlDecode(action)), form), 8);
        if (containsError(page.body())) {
            throw error("Keycloak 重置密码请求被拒绝");
        }
        String link = mailbox.awaitLink(email, "action-token", "Reset");
        page = followRedirects(get(URI.create(link)), 12);
        for (int step = 0; step < 8; step++) {
            int status = page.status();
            if (status >= 300 && status < 400) {
                String location = header(page.headers(), "location");
                if (location == null || location.isBlank()) {
                    throw error("Keycloak 重置链接缺少重定向");
                }
                URI next = page.uri().resolve(location);
                if (isLoopbackCallback(next)) {
                    // Keycloak 完成 UPDATE_PASSWORD 后回到最初授权请求的 redirect_uri；
                    // 重置流程本身已成功，不能也不需要访问 loopback 回调。
                    return;
                }
                page = get(next);
                continue;
            }
            if (status != 200) {
                throw error("Keycloak 重置流程返回 HTTP " + status);
            }
            if (containsError(page.body())) {
                throw error("Keycloak 重置流程返回错误页");
            }
            String updateAction = formAction(page.body(), "kc-passwd-update-form");
            if (updateAction == null) {
                updateAction = anyPasswordFormAction(page.body());
            }
            if (updateAction == null) {
                String next = continueLink(page.body());
                if (next != null) {
                    page = get(page.uri().resolve(htmlDecode(next)));
                    continue;
                }
                if (page.body().contains("kc-form-login") || page.body().contains("kc-info-message")) {
                    return;
                }
                throw error("无法识别的 Keycloak 重置页面: " + title(page.body()));
            }
            Map<String, String> updateForm = hiddenInputs(page.body(), "kc-passwd-update-form");
            if (updateForm.isEmpty()) {
                updateForm = hiddenInputsAnywhere(page.body());
            }
            putIfFormAccepts(page.body(), updateForm, "password-new", newPassword);
            putIfFormAccepts(page.body(), updateForm, "password", newPassword);
            putIfFormAccepts(page.body(), updateForm, "password-confirm", newPassword);
            putIfFormAccepts(page.body(), updateForm, "passwordConfirm", newPassword);
            page = followRedirects(post(page.uri().resolve(htmlDecode(updateAction)), updateForm), 8);
            if (containsError(page.body())) {
                throw error("Keycloak 更新密码被拒绝");
            }
            return;
        }
        throw error("Keycloak 重置密码步骤过多");
    }

    /** 用于 GET Keycloak 登录页的授权端点地址（不需要占用 loopback 端口）。 */
    public URI loginEntryUri() {
        String challenge = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        return URI.create(settings.issuer() + "/protocol/openid-connect/auth"
                + "?response_type=code"
                + "&client_id=" + enc(settings.clientId())
                + "&redirect_uri=" + enc(settings.redirectUri().toString())
                + "&scope=" + enc(settings.scopeString())
                + "&state=" + enc("e2e-reset-" + System.nanoTime())
                + "&nonce=" + enc("e2e-reset-nonce")
                + "&code_challenge_method=S256"
                + "&code_challenge=" + enc(challenge));
    }

    private record Page(URI uri, int status, Map<String, String> headers, String body) {
    }

    private Page followRedirects(Page page, int maxSteps) {
        Page current = page;
        for (int i = 0; i < maxSteps; i++) {
            int status = current.status();
            if (status < 300 || status >= 400) {
                return current;
            }
            String location = header(current.headers(), "location");
            if (location == null || location.isBlank()) {
                return current;
            }
            URI next = current.uri().resolve(location);
            if (isLoopbackCallback(next)) {
                return current;
            }
            current = get(next);
        }
        return current;
    }

    private Page get(URI uri) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).GET();
        String cookie = cookieHeader();
        if (!cookie.isEmpty()) {
            builder.header("Cookie", cookie);
        }
        return send(builder.build(), uri);
    }

    private Page post(URI uri, Map<String, String> form) {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (body.length() > 0) {
                body.append('&');
            }
            body.append(enc(entry.getKey())).append('=').append(enc(entry.getValue()));
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        String cookie = cookieHeader();
        if (!cookie.isEmpty()) {
            builder.header("Cookie", cookie);
        }
        return send(builder.build(), uri);
    }

    private Page send(HttpRequest request, URI uri) {
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            Map<String, String> headers = new LinkedHashMap<>();
            response.headers().map().forEach((key, values) -> {
                if (!values.isEmpty()) {
                    headers.put(key.toLowerCase(Locale.ROOT), values.get(0));
                }
            });
            captureCookies(response.headers());
            return new Page(uri, response.statusCode(), headers, response.body());
        } catch (IOException e) {
            throw error("访问 Keycloak 失败: " + safeUri(uri) + " (" + e.getClass().getSimpleName() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw error("Keycloak 交互被中断");
        }
    }

    private void captureCookies(java.net.http.HttpHeaders rawHeaders) {
        for (String setCookie : rawHeaders.allValues("set-cookie")) {
            String pair = setCookie.split(";", 2)[0].trim();
            int index = pair.indexOf('=');
            if (index <= 0) {
                continue;
            }
            String name = pair.substring(0, index).trim();
            String value = pair.substring(index + 1).trim();
            if (name.isEmpty() || name.startsWith("$")) {
                continue;
            }
            String lower = setCookie.toLowerCase(Locale.ROOT);
            boolean expired = lower.contains("max-age=0") || lower.contains("expires=thu, 01 jan 1970");
            if (expired) {
                cookies.remove(name);
            } else {
                cookies.put(name, value);
            }
        }
    }

    private String cookieHeader() {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : cookies.entrySet()) {
            if (builder.length() > 0) {
                builder.append("; ");
            }
            builder.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return builder.toString();
    }

    private static String resetLink(String html) {
        Matcher matcher = LINK_TAG.matcher(html);
        while (matcher.find()) {
            String href = attr(matcher.group(), "href");
            if (href != null && href.contains("reset-credentials")) {
                return href;
            }
        }
        return null;
    }

    private static String continueLink(String html) {
        Matcher matcher = LINK_TAG.matcher(html);
        while (matcher.find()) {
            String tag = matcher.group();
            String href = attr(tag, "href");
            if (href == null) {
                continue;
            }
            String text = tag.replaceAll("(?s)<[^>]+>", " ").toLowerCase(Locale.ROOT);
            if (text.contains("continue") || text.contains("proceed")) {
                return href;
            }
        }
        return null;
    }

    private static String anyPasswordFormAction(String html) {
        Matcher matcher = FORM_TAG.matcher(html);
        while (matcher.find()) {
            String tag = matcher.group();
            if (tag.toLowerCase(Locale.ROOT).contains("password")) {
                return attr(tag, "action");
            }
        }
        return null;
    }

    private static String formAction(String html, String formId) {
        Matcher matcher = FORM_TAG.matcher(html);
        while (matcher.find()) {
            String tag = matcher.group();
            if (tag.contains(formId)) {
                return attr(tag, "action");
            }
        }
        return null;
    }

    private static Map<String, String> hiddenInputs(String html, String formId) {
        Map<String, String> result = new LinkedHashMap<>();
        int start = html.indexOf(formId);
        if (start < 0) {
            return result;
        }
        int formStart = html.lastIndexOf("<form", start);
        int formEnd = html.indexOf("</form>", start);
        String block = formStart >= 0 && formEnd > formStart ? html.substring(formStart, formEnd) : html;
        Matcher matcher = INPUT_TAG.matcher(block);
        while (matcher.find()) {
            String tag = matcher.group();
            if ("hidden".equalsIgnoreCase(attr(tag, "type"))) {
                String name = attr(tag, "name");
                if (name != null) {
                    result.put(name, attr(tag, "value") == null ? "" : attr(tag, "value"));
                }
            }
        }
        return result;
    }

    private static Map<String, String> hiddenInputsAnywhere(String html) {
        Map<String, String> result = new LinkedHashMap<>();
        Matcher matcher = INPUT_TAG.matcher(html);
        while (matcher.find()) {
            String tag = matcher.group();
            if ("hidden".equalsIgnoreCase(attr(tag, "type"))) {
                String name = attr(tag, "name");
                if (name != null) {
                    result.put(name, attr(tag, "value") == null ? "" : attr(tag, "value"));
                }
            }
        }
        return result;
    }

    private static void putIfFormAccepts(String html, Map<String, String> form, String name, String value) {
        Matcher matcher = INPUT_TAG.matcher(html);
        while (matcher.find()) {
            if (name.equals(attr(matcher.group(), "name"))) {
                form.put(name, value);
                return;
            }
        }
    }

    private static boolean containsError(String body) {
        return body.contains("kc-error-message") || body.contains("Invalid username or password")
                || body.contains("We are sorry");
    }

    private static String attr(String tag, String name) {
        Pattern pattern = Pattern.compile("(?i)\\b" + Pattern.quote(name) + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)')");
        Matcher matcher = pattern.matcher(tag);
        return matcher.find() ? (matcher.group(2) != null ? matcher.group(2) : matcher.group(3)) : null;
    }

    private static String header(Map<String, String> headers, String name) {
        return headers.get(name.toLowerCase(Locale.ROOT));
    }

    private static String title(String html) {
        Matcher matcher = TITLE_TAG.matcher(html);
        return matcher.find() ? htmlDecode(matcher.group(1)).trim() : "unknown";
    }

    private static String htmlDecode(String value) {
        return value.replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&#x2F;", "/").replace("&#47;", "/")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ");
    }

    private static boolean isLoopbackCallback(URI uri) {
        return uri != null && "127.0.0.1".equals(uri.getHost())
                && uri.getPath() != null && uri.getPath().startsWith("/callback");
    }

    private static String safeUri(URI uri) {
        if (uri == null) {
            return "null";
        }
        return uri.getScheme() + "://" + uri.getHost() + ":" + uri.getPort() + uri.getPath();
    }

    private static void debug(String phase, Page page) {
        if ("1".equals(System.getenv("FA_E2E_DEBUG"))) {
            System.err.println("DBG reset " + phase + " status=" + page.status()
                    + " uri=" + safeUri(page.uri()) + " title=" + title(page.body())
                    + " loginForm=" + page.body().contains("kc-form-login")
                    + " resetForm=" + page.body().contains("kc-reset-password-form")
                    + " updateForm=" + page.body().contains("kc-passwd-update-form"));
        }
    }

    private static String enc(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static RuntimeException error(String message) {
        return new IllegalStateException(message);
    }
}
