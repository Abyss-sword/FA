package cloud.credentials;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.CloudTokens;
import application.cloud.credentials.CloudTokenStorageException;
import application.cloud.credentials.WindowsDpapiCloudTokenStore;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.UserPrincipal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.identity.IdentityDatabase;
import util.AppLog;
import util.AppPreferences;
import util.StoragePaths;

/**
 * Windows DPAPI 安全令牌存储测试（3.4-B）。
 *
 * <p>所有测试只写 JUnit 临时目录：业务数据目录用 {@code -Dfitnessanalyzer.dataDir} 注入，
 * DPAPI 令牌目录用 {@code -DFA_CLOUD_TOKEN_DIR} 注入，绝不触碰真实用户 %APPDATA%/%LOCALAPPDATA%。
 * 非 Windows 环境通过 JUnit assumption 跳过。</p>
 */
class WindowsDpapiCloudTokenStoreTest {

    private static final String ACCOUNT_A =
            "https://127.0.0.1:8180/realms/fitnessanalyzer|subject-a";
    private static final String ACCOUNT_B =
            "https://127.0.0.1:8180/realms/fitnessanalyzer|subject-b";
    private static final String ACCOUNT_OTHER_ISSUER =
            "https://other-issuer.example/realms/fitnessanalyzer|subject-a";

    @TempDir
    Path tempDir;

    private Path dataRoot;
    private Path tokenRoot;
    private WindowsDpapiCloudTokenStore store;

    @BeforeEach
    void setUp() {
        Assumptions.assumeTrue(isWindows(), "Windows DPAPI 适配器测试仅在 Windows 运行");
        dataRoot = tempDir.resolve("data");
        tokenRoot = tempDir.resolve("secure-tokens");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataRoot.toString());
        System.setProperty(WindowsDpapiCloudTokenStore.TOKEN_DIR_PROPERTY, tokenRoot.toString());
        System.clearProperty(WindowsDpapiCloudTokenStore.POWERSHELL_PROPERTY);
        StoragePaths.resetForTesting();
        store = new WindowsDpapiCloudTokenStore();
    }

    @AfterEach
    void tearDown() {
        if (store != null) {
            store.close();
        }
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        System.clearProperty(WindowsDpapiCloudTokenStore.TOKEN_DIR_PROPERTY);
        System.clearProperty(WindowsDpapiCloudTokenStore.POWERSHELL_PROPERTY);
        StoragePaths.resetForTesting();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    private static CloudTokens tokens(String prefix) {
        String unique = UUID.randomUUID().toString().replace("-", "");
        return new CloudTokens(
                prefix + ".access." + unique + "." + "a".repeat(32),
                prefix + ".refresh." + unique + "." + "b".repeat(32),
                prefix + ".id." + unique + "." + "c".repeat(32),
                "Bearer",
                Instant.now().plusSeconds(3600).getEpochSecond(),
                "openid profile email offline_access");
    }

    private List<Path> tokenFiles() throws IOException {
        return regularFiles(tokenRoot);
    }

    private static List<Path> regularFiles(Path root) throws IOException {
        if (root == null || !Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile).sorted().toList();
        }
    }

    private static UserPrincipal currentUser() throws IOException {
        return FileSystems.getDefault().getUserPrincipalLookupService()
                .lookupPrincipalByName(System.getProperty("user.name"));
    }

    private static void assertOnlyCurrentUser(List<AclEntry> acl, UserPrincipal current) {
        assertFalse(acl.isEmpty(), "ACL 不应为空");
        for (AclEntry entry : acl) {
            assertEquals(AclEntryType.ALLOW, entry.type());
            assertEquals(current, entry.principal(), "ACL 只应授权当前 Windows 用户");
        }
    }

    @Test
    @DisplayName("生产默认目录为 LOCALAPPDATA/FitnessAnalyzer/cloud-identity")
    void defaultDirectoryIsLocalAppData() {
        String localAppData = System.getenv("LOCALAPPDATA");
        Assumptions.assumeTrue(localAppData != null && !localAppData.isBlank());
        assertEquals(Paths.get(localAppData, "FitnessAnalyzer", "cloud-identity")
                        .toAbsolutePath().normalize(),
                WindowsDpapiCloudTokenStore.defaultStorageDirectory());
    }

    @Test
    @DisplayName("可用性/适配器名与 FA_CLOUD_TOKEN_DIR 目录注入")
    void reportsAvailabilityAndInjectedDirectory() {
        assertTrue(store.available(), "Windows 自带 PowerShell + DPAPI 应可用");
        assertFalse(store.adapterName().isBlank());
        assertTrue(store.adapterName().contains("DPAPI"));
        assertEquals(tokenRoot.toAbsolutePath().normalize(), store.storageDirectory());
    }

    @Test
    @DisplayName("保存/读取/删除往返；文件名仅为 accountKey 的 SHA-256")
    void saveLoadDeleteRoundTrip() throws Exception {
        CloudTokens expected = tokens("roundtrip");
        assertTrue(store.load(ACCOUNT_A).isEmpty());

        store.save(ACCOUNT_A, expected);
        assertEquals(expected, store.load(ACCOUNT_A).orElseThrow());

        List<Path> files = tokenFiles();
        assertEquals(1, files.size());
        String fileName = files.get(0).getFileName().toString();
        assertEquals(68, fileName.length(), "SHA-256 十六进制 64 位 + .bin");
        assertTrue(fileName.endsWith(".bin"));
        for (int i = 0; i < 64; i++) {
            char c = fileName.charAt(i);
            assertTrue((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'),
                    "文件名必须是 SHA-256 小写十六进制");
        }
        assertFalse(fileName.contains("subject"));

        store.delete(ACCOUNT_A);
        assertTrue(store.load(ACCOUNT_A).isEmpty());
        assertFalse(Files.exists(files.get(0)));
        store.delete(ACCOUNT_A);
    }

    @Test
    @DisplayName("覆盖更新：轮换令牌只保留一份密文文件")
    void overwriteReplacesTokens() throws Exception {
        CloudTokens first = tokens("first");
        CloudTokens second = tokens("second");

        store.save(ACCOUNT_A, first);
        byte[] before = Files.readAllBytes(tokenFiles().get(0));
        store.save(ACCOUNT_A, second);
        byte[] after = Files.readAllBytes(tokenFiles().get(0));

        assertEquals(second, store.load(ACCOUNT_A).orElseThrow());
        assertFalse(Arrays.equals(before, after), "覆盖后密文必须变化");
        assertEquals(1, tokenFiles().size(), "轮换不得留下旧令牌文件");
    }

    @Test
    @DisplayName("账号隔离：不同 issuer/subject 的令牌互不覆盖、删除互不影响")
    void isolatesAccounts() throws Exception {
        CloudTokens a = tokens("a");
        CloudTokens b = tokens("b");
        CloudTokens c = tokens("c");

        store.save(ACCOUNT_A, a);
        store.save(ACCOUNT_B, b);
        store.save(ACCOUNT_OTHER_ISSUER, c);

        assertEquals(3, tokenFiles().size());
        assertEquals(a, store.load(ACCOUNT_A).orElseThrow());
        assertEquals(b, store.load(ACCOUNT_B).orElseThrow());
        assertEquals(c, store.load(ACCOUNT_OTHER_ISSUER).orElseThrow());

        store.delete(ACCOUNT_A);
        assertTrue(store.load(ACCOUNT_A).isEmpty());
        assertEquals(b, store.load(ACCOUNT_B).orElseThrow());
        assertEquals(c, store.load(ACCOUNT_OTHER_ISSUER).orElseThrow());
    }

    @Test
    @DisplayName("支持超过 Credential Manager 2560 字节 blob 上限的令牌")
    void supportsTokensBeyondCredentialManagerBlobLimit() throws Exception {
        CloudTokens large = new CloudTokens(
                "eyJhbGciOiJSUzI1NiJ9." + "A".repeat(4096) + ".signature",
                "refresh-" + "R".repeat(3000),
                "id-" + "I".repeat(3000),
                "Bearer",
                Instant.now().plusSeconds(3600).getEpochSecond(),
                "openid profile email");

        store.save(ACCOUNT_A, large);
        assertEquals(large, store.load(ACCOUNT_A).orElseThrow());
        assertTrue(Files.size(tokenFiles().get(0)) > 2560,
                "DPAPI 文件方案不应受 Credential Manager 2560 字节 blob 上限限制");
    }

    @Test
    @DisplayName("空文件/垃圾内容/截断密文均返回 empty 且不崩溃")
    void corruptFilesReturnEmpty() throws Exception {
        store.save(ACCOUNT_A, tokens("corrupt"));
        Path file = tokenFiles().get(0);

        Files.write(file, new byte[0]);
        assertDoesNotThrow(() -> store.load(ACCOUNT_A));
        assertTrue(store.load(ACCOUNT_A).isEmpty(), "空文件必须按未登录处理");

        Files.write(file, "{\"accessToken\":\"plaintext\"}".getBytes(StandardCharsets.UTF_8));
        assertTrue(store.load(ACCOUNT_A).isEmpty(), "非 DPAPI 内容必须按未登录处理");

        store.save(ACCOUNT_A, tokens("valid-again"));
        byte[] valid = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(valid, valid.length / 2));
        assertTrue(store.load(ACCOUNT_A).isEmpty(), "截断密文必须按未登录处理");
    }

    @Test
    @DisplayName("被替换的他人令牌文件因载荷 account 绑定不匹配而拒绝")
    void swappedForeignFileReturnsEmpty() throws Exception {
        store.save(ACCOUNT_A, tokens("owner-a"));
        Path fileA = tokenFiles().get(0);
        Set<Path> existing = new HashSet<>(tokenFiles());

        CloudTokens b = tokens("owner-b");
        store.save(ACCOUNT_B, b);
        Path fileB = tokenFiles().stream()
                .filter(path -> !existing.contains(path))
                .findFirst()
                .orElseThrow();

        Files.copy(fileA, fileB, StandardCopyOption.REPLACE_EXISTING);
        assertTrue(store.load(ACCOUNT_B).isEmpty(),
                "文件必须绑定 accountKey，不能把 A 的令牌读成 B 的令牌");
        assertFalse(store.load(ACCOUNT_A).isEmpty());
    }

    @Test
    @DisplayName("删除不存在的账号静默成功（幂等）")
    void deleteMissingAccountIsIdempotent() {
        assertDoesNotThrow(() -> store.delete("never-saved-account"));
        assertDoesNotThrow(() -> store.delete("never-saved-account"));
        assertDoesNotThrow(() -> store.delete(null));
        assertDoesNotThrow(() -> store.delete("   "));
    }

    @Test
    @DisplayName("拒绝空 accountKey 与空令牌；空白 key 的读取/删除安全处理")
    void rejectsInvalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> store.save("   ", tokens("x")));
        assertThrows(IllegalArgumentException.class, () -> store.save(ACCOUNT_A, null));
        assertTrue(store.load("  ").isEmpty());
        assertTrue(store.load(null).isEmpty());
    }

    @Test
    @DisplayName("安全边界：令牌只存在于 DPAPI 密文；identity.db/偏好/工作区/日志/备份无明文")
    void tokensOnlyExistInEncryptedSecureStore() throws Exception {
        Files.createDirectories(dataRoot);
        new IdentityDatabase(dataRoot.resolve("identity.db")).initialize();
        AppPreferences.setString("cloud.lastEmail", "user@example.com");
        AppLog.info("cloud token security scan test");

        Path workspace = dataRoot.resolve("workspaces").resolve("ws-a");
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve("fitness_analyzer.db"),
                "workspace-business-marker", StandardCharsets.UTF_8);
        Path backups = dataRoot.resolve("backup");
        Files.createDirectories(backups);
        Files.writeString(backups.resolve("fitness_analyzer-20261205-150000.db"),
                "backup-marker", StandardCharsets.UTF_8);

        CloudTokens saved = tokens("scan");
        store.save(ACCOUNT_A, saved);
        assertFalse(store.load(ACCOUNT_A).isEmpty());

        assertFalse(store.storageDirectory().startsWith(dataRoot.toAbsolutePath().normalize()),
                "DPAPI 目录不得位于数据目录/工作区内");
        List<Path> scanned = regularFiles(dataRoot);
        assertTrue(scanned.size() >= 4,
                "应实际扫描 identity.db/app_prefs/日志/工作区/备份，实际 " + scanned.size());

        List<String> secrets = List.of(saved.accessToken(), saved.refreshToken(), saved.idToken());
        for (Path file : scanned) {
            String text = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
            for (String secret : secrets) {
                assertFalse(text.contains(secret), "明文令牌不得出现在 " + file);
            }
        }

        List<Path> tokenFiles = tokenFiles();
        assertEquals(1, tokenFiles.size());
        byte[] raw = Files.readAllBytes(tokenFiles.get(0));
        String rawAsText = new String(raw, StandardCharsets.ISO_8859_1);
        for (String secret : secrets) {
            assertFalse(rawAsText.contains(secret), "令牌文件不得包含明文令牌");
        }
        assertFalse(rawAsText.contains("accessToken"));
        assertFalse(new String(raw, StandardCharsets.UTF_8).stripLeading().startsWith("{"),
                "DPAPI 文件不得是明文 JSON");
        assertTrue(raw.length > 100);
    }

    @Test
    @DisplayName("令牌目录与文件的 ACL 只授权当前 Windows 用户")
    void tightensAclToCurrentUser() throws Exception {
        store.save(ACCOUNT_A, tokens("acl"));
        Path file = tokenFiles().get(0);
        AclFileAttributeView dirView = Files.getFileAttributeView(tokenRoot,
                AclFileAttributeView.class);
        AclFileAttributeView fileView = Files.getFileAttributeView(file,
                AclFileAttributeView.class);
        Assumptions.assumeTrue(dirView != null && fileView != null, "文件系统不支持 ACL");

        UserPrincipal current = currentUser();
        assertOnlyCurrentUser(dirView.getAcl(), current);
        assertOnlyCurrentUser(fileView.getAcl(), current);
    }

    @Test
    @DisplayName("PowerShell 缺失：available=false、save 失败闭合、不落任何明文")
    void failsClosedWhenPowerShellMissing() throws Exception {
        WindowsDpapiCloudTokenStore broken = new WindowsDpapiCloudTokenStore(
                tokenRoot, tempDir.resolve("missing-powershell.exe").toString());
        assertFalse(broken.available());

        CloudTokens sensitive = tokens("blocked");
        CloudTokenStorageException error = assertThrows(CloudTokenStorageException.class,
                () -> broken.save(ACCOUNT_A, sensitive));
        assertFalse(error.getMessage().contains(sensitive.accessToken()));
        assertFalse(error.getMessage().contains(sensitive.refreshToken()));
        assertFalse(error.getMessage().contains(sensitive.idToken()));
        assertTrue(broken.load(ACCOUNT_A).isEmpty());
        assertTrue(tokenFiles().isEmpty(), "不可用时不得创建任何令牌文件");

        List<String> secrets = List.of(sensitive.accessToken(),
                sensitive.refreshToken(), sensitive.idToken());
        for (Path file : regularFiles(tempDir)) {
            String text = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
            for (String secret : secrets) {
                assertFalse(text.contains(secret), "失败闭合时不得写明文：" + file);
            }
        }
    }

    @Test
    @DisplayName("FA_CLOUD_DPAPI_POWERSHELL 指向不存在命令：available=false 且不落明文")
    void failsClosedWhenPowerShellPropertyPointsToMissingCommand() throws Exception {
        System.setProperty(WindowsDpapiCloudTokenStore.POWERSHELL_PROPERTY,
                tempDir.resolve("missing-injected-powershell.exe").toString());
        try {
            WindowsDpapiCloudTokenStore broken = new WindowsDpapiCloudTokenStore();
            assertFalse(broken.available());

            CloudTokens sensitive = tokens("property-blocked");
            assertThrows(CloudTokenStorageException.class,
                    () -> broken.save(ACCOUNT_A, sensitive));
            assertTrue(broken.load(ACCOUNT_A).isEmpty());
            assertTrue(tokenFiles().isEmpty(), "不可用时不得创建任何令牌文件");

            List<String> secrets = List.of(sensitive.accessToken(),
                    sensitive.refreshToken(), sensitive.idToken());
            for (Path file : regularFiles(tempDir)) {
                String text = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
                for (String secret : secrets) {
                    assertFalse(text.contains(secret), "失败闭合时不得写明文：" + file);
                }
            }
        } finally {
            System.clearProperty(WindowsDpapiCloudTokenStore.POWERSHELL_PROPERTY);
        }
    }

    @Test
    @DisplayName("注入存在但非 PowerShell 的可执行文件：DPAPI 探针失败即不可用")
    void failsClosedWhenConfiguredExecutableIsNotPowerShell() throws Exception {
        String systemRoot = System.getenv("SystemRoot");
        Assumptions.assumeTrue(systemRoot != null && !systemRoot.isBlank());
        Path whoami = Paths.get(systemRoot, "System32", "whoami.exe");
        Assumptions.assumeTrue(Files.isRegularFile(whoami), "whoami.exe 不存在，跳过");

        WindowsDpapiCloudTokenStore broken = new WindowsDpapiCloudTokenStore(
                tokenRoot, whoami.toString());
        assertFalse(broken.available(), "非 PowerShell 命令不能让 DPAPI 探针通过");
        assertThrows(CloudTokenStorageException.class,
                () -> broken.save(ACCOUNT_A, tokens("wrong-exe")));
        assertTrue(tokenFiles().isEmpty());
    }

    @Test
    @DisplayName("性能：冷启动一次后热路径 save/load 平均 ≤500ms（输出证据）")
    void warmPathMeetsLatencyBudget() {
        // 第一次 save 包含本实例的 PowerShell/DPAPI worker 冷启动；不设上限，只记录。
        CloudTokens cold = tokens("perf-cold");
        long coldStarted = System.nanoTime();
        store.save(ACCOUNT_A, cold);
        long coldStartMs = (System.nanoTime() - coldStarted) / 1_000_000L;
        assertEquals(cold, store.load(ACCOUNT_A).orElseThrow());

        int rounds = 10;
        long saveTotalMs = 0L;
        long loadTotalMs = 0L;
        long saveMaxMs = 0L;
        long loadMaxMs = 0L;
        for (int round = 0; round < rounds; round++) {
            CloudTokens expected = tokens("perf-" + round);
            long saveStarted = System.nanoTime();
            store.save(ACCOUNT_A, expected);
            long saveDone = System.nanoTime();
            CloudTokens loaded = store.load(ACCOUNT_A).orElseThrow();
            long loadDone = System.nanoTime();
            assertEquals(expected, loaded, "热路径读取必须返回刚保存的令牌");

            long saveMs = (saveDone - saveStarted) / 1_000_000L;
            long loadMs = (loadDone - saveDone) / 1_000_000L;
            saveTotalMs += saveMs;
            loadTotalMs += loadMs;
            saveMaxMs = Math.max(saveMaxMs, saveMs);
            loadMaxMs = Math.max(loadMaxMs, loadMs);
            System.out.printf("[DPAPI-PERF] round=%d saveMs=%d loadMs=%d%n", round, saveMs, loadMs);
        }

        double saveAvgMs = (double) saveTotalMs / rounds;
        double loadAvgMs = (double) loadTotalMs / rounds;
        System.out.printf("[DPAPI-PERF] coldStartMs=%d warmRounds=%d saveAvgMs=%.1f saveMaxMs=%d "
                        + "loadAvgMs=%.1f loadMaxMs=%d budgetAvgMs=500%n",
                coldStartMs, rounds, saveAvgMs, saveMaxMs, loadAvgMs, loadMaxMs);
        assertTrue(saveAvgMs <= 500.0,
                "热路径 save 平均必须 ≤500ms，实际 " + saveAvgMs + "ms");
        assertTrue(loadAvgMs <= 500.0,
                "热路径 load 平均必须 ≤500ms，实际 " + loadAvgMs + "ms");
    }

    @Test
    @DisplayName("并发 save/load：worker 串行、不同账号不串、同账号文件不损坏")
    void concurrentSaveLoadKeepsAccountsAndFilesConsistent() throws Exception {
        int threads = 6;
        int accountsPerThread = 2;
        int iterations = 8;
        List<String> accounts = new ArrayList<>();
        for (int thread = 0; thread < threads; thread++) {
            for (int index = 0; index < accountsPerThread; index++) {
                accounts.add("thread-" + thread + "-account-" + index);
            }
        }

        Map<String, CloudTokens> lastWritten = new ConcurrentHashMap<>();
        for (String account : accounts) {
            CloudTokens initial = tokens(account);
            lastWritten.put(account, initial);
            store.save(account, initial);
        }

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        long concurrentStarted = System.nanoTime();
        try {
            for (int thread = 0; thread < threads; thread++) {
                final int threadIndex = thread;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int iteration = 0; iteration < iterations; iteration++) {
                        for (int index = 0; index < accountsPerThread; index++) {
                            String account = "thread-" + threadIndex + "-account-" + index;
                            CloudTokens round = tokens(account + "-iteration-" + iteration);
                            store.save(account, round);
                            assertEquals(round, store.load(account).orElseThrow(),
                                    "并发读取必须返回本账号刚写入的令牌");
                            lastWritten.put(account, round);
                        }
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(120L, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        long concurrentMs = (System.nanoTime() - concurrentStarted) / 1_000_000L;

        for (String account : accounts) {
            assertEquals(lastWritten.get(account), store.load(account).orElseThrow(),
                    "并发结束后账号令牌必须完整");
        }

        // 同一账号被多线程反复覆盖：只允许留下一个可解密、account 绑定正确的密文文件。
        String shared = "shared-account-contention";
        Map<String, CloudTokens> candidates = new ConcurrentHashMap<>();
        ExecutorService contentionPool = Executors.newFixedThreadPool(threads);
        CountDownLatch contentionStart = new CountDownLatch(1);
        List<Future<?>> contentionFutures = new ArrayList<>();
        try {
            for (int thread = 0; thread < threads; thread++) {
                final int threadIndex = thread;
                contentionFutures.add(contentionPool.submit(() -> {
                    contentionStart.await();
                    for (int iteration = 0; iteration < 6; iteration++) {
                        CloudTokens candidate = tokens("shared-" + threadIndex + "-" + iteration);
                        store.save(shared, candidate);
                        candidates.put(candidate.accessToken(), candidate);
                        // 同一账号并发读：读方要么拿到旧版本、要么拿到新版本，不得读坏/读空。
                        CloudTokens observed = store.load(shared).orElseThrow();
                        assertTrue(observed.accessToken().startsWith("shared-"),
                                "并发读只能读到某个完整版本");
                    }
                    return null;
                }));
            }
            contentionStart.countDown();
            for (Future<?> future : contentionFutures) {
                future.get(120L, TimeUnit.SECONDS);
            }
        } finally {
            contentionPool.shutdownNow();
        }
        CloudTokens winner = store.load(shared).orElseThrow();
        assertTrue(candidates.containsKey(winner.accessToken()),
                "同账号并发覆盖后必须留下其中一个完整令牌，而不是损坏文件");
        assertEquals(accounts.size() + 1, tokenFiles().size(), "并发不得留下临时/旧令牌文件");
        System.out.printf("[DPAPI-PERF] concurrent threads=%d accounts=%d iterations=%d "
                        + "sharedWriters=%d totalMs=%d%n",
                threads, accounts.size(), iterations, threads, concurrentMs);
    }
}
