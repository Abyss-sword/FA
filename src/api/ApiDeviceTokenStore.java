package api;

import application.JsonLite;
import util.SimpleJson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 设备令牌存储：仅落盘 SHA-256 指纹；支持过期、撤销、持久化与重启后校验。
 *
 * <p>3.4-A 起令牌绑定本地工作区：{@code workspaceId/workspaceName} 在构造时由启动方传入
 * （见 {@code ApiServer}）。校验时若令牌已绑定其他工作区则拒绝，避免复制/恢复
 * devices.json 后跨工作区读取；旧记录（无 workspaceId）在首次成功校验后补写当前工作区，
 * 视为一次性迁移。未传工作区（测试/headless/legacy 兼容模式）保持旧行为。</p>
 */
public final class ApiDeviceTokenStore {

    public static final String FILE_NAME = "devices.json";
    public static final int TOKEN_BYTES = 32;

    private static final Set<String> DEFAULT_SCOPES = Set.of("today", "training", "training:write",
            "nutrition", "profile");
    private static final SecureRandom RANDOM = new SecureRandom();

    private record Stored(ApiDevice device, String tokenHash) {
    }

    private final Path file;
    private final String workspaceId;
    private final String workspaceName;
    private final List<Stored> devices = new ArrayList<>();
    private boolean loaded;

    /** 未绑定工作区（测试/headless/legacy 兼容）：保持 3.3 行为。 */
    public ApiDeviceTokenStore(Path dataDir) {
        this(dataDir, null, null);
    }

    /**
     * 绑定工作区的令牌存储。
     *
     * @param dataDir      令牌文件所在目录（生产为当前工作区目录）
     * @param workspaceId  创建/校验令牌的工作区 id；null 表示不启用工作区校验
     * @param workspaceName 工作区显示名（仅用于配对响应/审计，可为空）
     */
    public ApiDeviceTokenStore(Path dataDir, String workspaceId, String workspaceName) {
        this.file = dataDir.toAbsolutePath().normalize().resolve("api").resolve(FILE_NAME);
        this.workspaceId = normalize(workspaceId);
        this.workspaceName = normalize(workspaceName);
    }

    /** 绑定工作区 id；null 表示未绑定（旧行为）。 */
    public String workspaceId() {
        return workspaceId;
    }

    /** 绑定工作区名称；null 表示未绑定或旧记录未迁移。 */
    public String workspaceName() {
        return workspaceName;
    }

    /** 是否启用工作区绑定校验。 */
    public boolean workspaceBound() {
        return workspaceId != null;
    }

    /** 生成新令牌；返回明文令牌与设备摘要，明文只在本次响应出现。 */
    public synchronized IssuedToken issue(String deviceName, Duration ttl) {
        ensureLoaded();
        String name = deviceName == null || deviceName.isBlank() ? "Mobile device" : deviceName.trim();
        if (name.length() > 80) {
            name = name.substring(0, 80);
        }
        byte[] raw = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        java.util.Arrays.fill(raw, (byte) 0);
        Instant now = Instant.now();
        ApiDevice device = new ApiDevice(UUID.randomUUID().toString(), name, DEFAULT_SCOPES,
                now, now, now.plus(ttl == null ? Duration.ofDays(30) : ttl), false,
                workspaceId, workspaceName);
        devices.add(new Stored(device, hash(token)));
        save();
        return new IssuedToken(token, device);
    }

    /**
     * 校验令牌；成功时更新 lastUsed 并返回设备。
     *
     * <p>跨工作区规则：store 有 workspaceId 且设备记录有另一个 workspaceId → 拒绝。
     * 设备记录 workspaceId 为空（旧格式）且 store 有 workspaceId → 补写当前工作区后返回，
     * 这就是旧 devices.json 的一次性迁移。</p>
     */
    public synchronized Optional<ApiDevice> validate(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        ensureLoaded();
        String digest = hash(token.trim());
        Instant now = Instant.now();
        for (int i = 0; i < devices.size(); i++) {
            Stored stored = devices.get(i);
            if (!stored.tokenHash().equals(digest)) {
                continue;
            }
            ApiDevice device = stored.device();
            if (!device.active(now)) {
                return Optional.empty();
            }
            if (workspaceId != null && device.workspaceId() != null
                    && !workspaceId.equals(device.workspaceId())) {
                // 令牌属于另一个工作区：拒绝，绝不把旧工作区的设备迁移到当前工作区。
                return Optional.empty();
            }
            boolean migration = device.workspaceId() == null && workspaceId != null;
            ApiDevice refreshed = new ApiDevice(device.id(), device.name(), device.scopes(),
                    device.createdAt(), now, device.expiresAt(), false,
                    migration ? workspaceId : device.workspaceId(),
                    migration ? workspaceName : device.workspaceName());
            devices.set(i, new Stored(refreshed, digest));
            save();
            return Optional.of(refreshed);
        }
        return Optional.empty();
    }

    public synchronized boolean revoke(String deviceId) {
        ensureLoaded();
        for (int i = 0; i < devices.size(); i++) {
            Stored stored = devices.get(i);
            ApiDevice device = stored.device();
            if (device.id().equals(deviceId)) {
                ApiDevice revoked = new ApiDevice(device.id(), device.name(), device.scopes(),
                        device.createdAt(), device.lastUsedAt(), device.expiresAt(), true,
                        device.workspaceId(), device.workspaceName());
                devices.set(i, new Stored(revoked, stored.tokenHash()));
                save();
                return true;
            }
        }
        return false;
    }

    public synchronized int revokeAll() {
        ensureLoaded();
        int count = 0;
        Instant now = Instant.now();
        for (int i = 0; i < devices.size(); i++) {
            Stored stored = devices.get(i);
            ApiDevice device = stored.device();
            if (!device.revoked()) {
                devices.set(i, new Stored(new ApiDevice(device.id(), device.name(),
                        device.scopes(), device.createdAt(), device.lastUsedAt(), now, true,
                        device.workspaceId(), device.workspaceName()), stored.tokenHash()));
                count++;
            }
        }
        if (count > 0) {
            save();
        }
        return count;
    }

    public synchronized List<ApiDevice> list() {
        ensureLoaded();
        return devices.stream().map(Stored::device).toList();
    }

    public Path file() {
        return file;
    }

    private synchronized void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(Files.readString(file)));
            Object list = root.get("devices");
            for (Object item : SimpleJson.asArray(list)) {
                Map<String, Object> row = SimpleJson.asObject(item);
                String id = SimpleJson.string(row, "id");
                String name = SimpleJson.string(row, "name");
                String hash = SimpleJson.string(row, "tokenHash");
                if (id == null || hash == null) {
                    continue;
                }
                Set<String> scopes = new LinkedHashSet<>();
                for (Object scope : SimpleJson.asArray(row.get("scopes"))) {
                    if (scope instanceof String text) {
                        scopes.add(text);
                    }
                }
                ApiDevice device = new ApiDevice(id, name == null ? "Device" : name, scopes,
                        parseInstant(SimpleJson.string(row, "createdAt")),
                        parseInstant(SimpleJson.string(row, "lastUsedAt")),
                        parseInstant(SimpleJson.string(row, "expiresAt")),
                        Boolean.TRUE.equals(row.get("revoked")),
                        SimpleJson.string(row, "workspaceId"),
                        SimpleJson.string(row, "workspaceName"));
                devices.add(new Stored(device, hash));
            }
        } catch (RuntimeException | IOException invalid) {
            throw new IllegalStateException("读取 API 设备令牌文件失败；拒绝静默重置", invalid);
        }
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("version", 1);
            List<Object> rows = new ArrayList<>();
            for (Stored stored : devices) {
                ApiDevice device = stored.device();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", device.id());
                row.put("name", device.name());
                row.put("scopes", new ArrayList<>(device.scopes()));
                row.put("createdAt", device.createdAt().toString());
                row.put("lastUsedAt", device.lastUsedAt().toString());
                row.put("expiresAt", device.expiresAt().toString());
                row.put("revoked", device.revoked());
                if (device.workspaceId() != null) {
                    row.put("workspaceId", device.workspaceId());
                }
                if (device.workspaceName() != null) {
                    row.put("workspaceName", device.workspaceName());
                }
                row.put("tokenHash", stored.tokenHash());
                rows.add(row);
            }
            root.put("devices", rows);
            Path temp = Files.createTempFile(file.getParent(), "devices-", ".tmp");
            try {
                Files.writeString(temp, JsonLite.write(root), StandardCharsets.UTF_8);
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException failure) {
            throw new IllegalStateException("写入 API 设备令牌文件失败", failure);
        }
    }

    private static Instant parseInstant(String value) {
        try {
            return value == null || value.isBlank() ? Instant.EPOCH : Instant.parse(value);
        } catch (RuntimeException invalid) {
            return Instant.EPOCH;
        }
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** 新令牌；token 明文只出现一次。 */
    public record IssuedToken(String token, ApiDevice device) {
    }
}
