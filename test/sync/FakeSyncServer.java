package sync;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import util.SimpleJson;

/**
 * 假同步服务端（契约 §4/§5）：真实 HTTP + 设备键校验 + 幂等收据 + server_seq 游标 +
 * 冲突保留双方。只服务测试，不模拟鉴权/JWT 细节（Bearer 任意值即可）。
 */
final class FakeSyncServer implements AutoCloseable {

    static final class Stored {
        final long seq;
        final String entityType;
        final String entityId;
        final int revision;
        final boolean deleted;
        final String originDeviceId;
        final String clientCreatedAt;
        final String payload;
        final String sha256;

        Stored(long seq, String entityType, String entityId, int revision, boolean deleted,
               String originDeviceId, String clientCreatedAt, String payload, String sha256) {
            this.seq = seq;
            this.entityType = entityType;
            this.entityId = entityId;
            this.revision = revision;
            this.deleted = deleted;
            this.originDeviceId = originDeviceId;
            this.clientCreatedAt = clientCreatedAt;
            this.payload = payload;
            this.sha256 = sha256;
        }
    }

    private final HttpServer server;
    private final String deviceId;
    private final List<Stored> records = new ArrayList<>();
    private final Map<String, String> receipts = new LinkedHashMap<>();
    private final AtomicInteger requests = new AtomicInteger();
    private long lastAckSeq;
    private String lastSyncAt = "";
    private long maxSeq;
    private int conflictCount;
    private volatile boolean enabled = true;
    private volatile boolean rejectDevice;

    FakeSyncServer(String deviceId) {
        this.deviceId = deviceId;
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException("无法启动假同步服务端", e);
        }
        server.createContext("/v1/", this::handle);
        server.start();
    }

    String baseUri() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    int requestCount() {
        return requests.get();
    }

    int conflictCount() {
        return conflictCount;
    }

    synchronized long maxSeq() {
        return maxSeq;
    }

    synchronized long lastAckSeq() {
        return lastAckSeq;
    }

    synchronized long recordCount(String entityType) {
        return records.stream().filter(item -> item.entityType.equals(entityType)).count();
    }

    synchronized List<Stored> records(String entityType) {
        return records.stream().filter(item -> item.entityType.equals(entityType)).toList();
    }

    void setEnabled(boolean value) {
        this.enabled = value;
    }

    void setRejectDevice(boolean value) {
        this.rejectDevice = value;
    }

    /** 回退设备 ack（模拟客户端在 ack 前崩溃）。 */
    synchronized void resetAck(long cursor) {
        this.lastAckSeq = cursor;
    }

    /** 直接写入一条记录（模拟另一台设备 push / 服务端已有数据）；返回 serverSeq。 */
    synchronized long addRecord(String entityType, String entityId, int revision,
                                String payload, String originDeviceId) {
        maxSeq++;
        records.add(new Stored(maxSeq, entityType, entityId, revision, false, originDeviceId,
                "2026-12-07T08:00:00Z", payload, sha256(payload)));
        return maxSeq;
    }

    @Override
    public void close() {
        server.stop(0);
    }

    // ---------------------------------------------------------------- handler

    private void handle(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        try {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8);
            if (!"Bearer test-token".equals(exchange.getRequestHeaders()
                    .getFirst("Authorization"))) {
                send(exchange, 401, problem("unauthorized", "missing token"));
                return;
            }
            if (!enabled) {
                send(exchange, 403, problem("sync_not_enabled", "sync disabled"));
                return;
            }
            if (rejectDevice || !deviceId.equals(exchange.getRequestHeaders()
                    .getFirst("X-Device-Key"))) {
                send(exchange, 403, problem("device_not_active", "device revoked"));
                return;
            }
            if (path.endsWith("/sync/push")) {
                handlePush(exchange, body);
            } else if (path.endsWith("/sync/changes")) {
                handleChanges(exchange, exchange.getRequestURI().getQuery());
            } else if (path.endsWith("/sync/ack")) {
                handleAck(exchange, body);
            } else if (path.endsWith("/sync/state")) {
                synchronized (this) {
                    send(exchange, 200, stateJson());
                }
            } else {
                send(exchange, 404, problem("not_found", path));
            }
        } catch (RuntimeException e) {
            send(exchange, 500, problem("internal", String.valueOf(e.getMessage())));
        }
    }

    private void handlePush(HttpExchange exchange, String body) throws IOException {
        Map<String, Object> request = SimpleJson.asObject(SimpleJson.parse(body));
        String requestHash = sha256(body);
        String receiptId = SimpleJson.string(request, "receiptId");
        synchronized (this) {
            String previous = receipts.get(receiptId);
            if (previous != null) {
                if (previous.startsWith(requestHash + "\n")) {
                    send(exchange, 200, previous.substring(requestHash.length() + 1));
                } else {
                    send(exchange, 409, problem("receipt_mismatch", "receipt reuse"));
                }
                return;
            }
        }
        String requestDevice = SimpleJson.string(request, "deviceId");
        if (!deviceId.equals(requestDevice)) {
            send(exchange, 403, problem("device_mismatch", "device mismatch"));
            return;
        }
        List<Object> items = SimpleJson.asArray(request.get("records"));
        StringBuilder results = new StringBuilder("[");
        int accepted = 0;
        int duplicates = 0;
        int conflicts = 0;
        synchronized (this) {
            for (int index = 0; index < items.size(); index++) {
                Map<String, Object> item = SimpleJson.asObject(items.get(index));
                String entityType = SimpleJson.string(item, "entityType");
                String entityId = SimpleJson.string(item, "entityId");
                int revision = (int) SimpleJson.number(item, "revision", 1);
                boolean deleted = Boolean.TRUE.equals(item.get("deleted"));
                String payload = SimpleJson.string(item, "payload");
                String sha = sha256(payload);
                String outcome;
                long seq;
                Stored sameContent = records.stream().filter(record -> record.entityType
                        .equals(entityType) && record.entityId.equals(entityId)
                        && record.revision == revision && record.sha256.equals(sha))
                        .findFirst().orElse(null);
                if (sameContent != null) {
                    outcome = "DUPLICATE";
                    seq = sameContent.seq;
                    duplicates++;
                } else {
                    boolean conflicting = records.stream().anyMatch(record -> record.entityType
                            .equals(entityType) && record.entityId.equals(entityId)
                            && record.revision == revision);
                    maxSeq++;
                    seq = maxSeq;
                    records.add(new Stored(seq, entityType, entityId, revision, deleted,
                            requestDevice, SimpleJson.string(item, "clientCreatedAt"), payload,
                            sha));
                    if (conflicting) {
                        outcome = "CONFLICT";
                        conflicts++;
                        conflictCount++;
                    } else {
                        outcome = "STORED";
                        accepted++;
                    }
                }
                if (index > 0) {
                    results.append(',');
                }
                results.append("{\"index\":").append(index)
                        .append(",\"entityType\":").append(quote(entityType))
                        .append(",\"entityId\":").append(quote(entityId))
                        .append(",\"revision\":").append(revision)
                        .append(",\"serverSeq\":").append(seq)
                        .append(",\"outcome\":").append(quote(outcome))
                        .append(",\"sha256\":").append(quote(sha)).append('}');
            }
            results.append(']');
            String response = "{\"receiptId\":" + quote(receiptId)
                    + ",\"accepted\":" + accepted + ",\"duplicates\":" + duplicates
                    + ",\"conflicts\":" + conflicts + ",\"serverMaxSeq\":" + maxSeq
                    + ",\"records\":" + results + "}";
            receipts.put(receiptId, requestHash + "\n" + response);
            send(exchange, 200, response);
        }
    }

    private void handleChanges(HttpExchange exchange, String query) throws IOException {
        long afterSeq = 0;
        int limit = 100;
        if (query != null) {
            for (String part : query.split("&")) {
                String[] pair = part.split("=", 2);
                if (pair.length == 2 && "afterSeq".equals(pair[0])) {
                    afterSeq = Long.parseLong(pair[1]);
                } else if (pair.length == 2 && "limit".equals(pair[0])) {
                    limit = Integer.parseInt(pair[1]);
                }
            }
        }
        final long after = afterSeq;
        final int pageSize = limit;
        synchronized (this) {
            List<Stored> page = records.stream().filter(item -> item.seq > after)
                    .sorted(java.util.Comparator.comparingLong(item -> item.seq))
                    .limit(pageSize).toList();
            long nextSeq = page.isEmpty() ? after : page.get(page.size() - 1).seq;
            boolean hasMore = maxSeq > nextSeq;
            StringBuilder body = new StringBuilder("{\"records\":[");
            for (int index = 0; index < page.size(); index++) {
                Stored item = page.get(index);
                if (index > 0) {
                    body.append(',');
                }
                body.append("{\"serverSeq\":").append(item.seq)
                        .append(",\"entityType\":").append(quote(item.entityType))
                        .append(",\"entityId\":").append(quote(item.entityId))
                        .append(",\"revision\":").append(item.revision)
                        .append(",\"deleted\":").append(item.deleted)
                        .append(",\"originDeviceId\":").append(quote(item.originDeviceId))
                        .append(",\"clientCreatedAt\":").append(quote(item.clientCreatedAt))
                        .append(",\"payload\":").append(quote(item.payload))
                        .append(",\"sha256\":").append(quote(item.sha256))
                        .append(",\"storedAt\":\"2026-12-07T09:00:00Z\"}");
            }
            body.append("],\"nextSeq\":").append(nextSeq)
                    .append(",\"hasMore\":").append(hasMore)
                    .append(",\"serverMaxSeq\":").append(maxSeq).append('}');
            send(exchange, 200, body.toString());
        }
    }

    private void handleAck(HttpExchange exchange, String body) throws IOException {
        Map<String, Object> request = SimpleJson.asObject(SimpleJson.parse(body));
        long cursor = (long) SimpleJson.number(request, "cursor", -1);
        synchronized (this) {
            if (cursor < 0 || cursor > maxSeq || cursor < lastAckSeq) {
                send(exchange, 400, problem("invalid_cursor", "cursor " + cursor));
                return;
            }
            lastAckSeq = cursor;
            lastSyncAt = "2026-12-07T09:01:00Z";
            send(exchange, 200, "{\"acknowledgedCursor\":" + cursor
                    + ",\"lastSyncAt\":" + quote(lastSyncAt) + "}");
        }
    }

    private String stateJson() {
        return "{\"deviceId\":" + quote(deviceId) + ",\"lastAckSeq\":" + lastAckSeq
                + ",\"lastSyncAt\":" + quote(lastSyncAt) + ",\"serverMaxSeq\":" + maxSeq
                + "}";
    }

    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static String problem(String code, String message) {
        return "{\"code\":" + quote(code) + ",\"message\":" + quote(message) + "}";
    }

    private static String quote(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        out.append('"');
        return out.toString();
    }

    static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
