package sync;

import application.sync.SyncStateStore;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 契约 §7：同步状态文件只保存非敏感指针；损坏时按未启用处理，绝不静默启用。 */
class SyncStateStoreTest {

    @Test
    void stateFileRoundTripsAndContainsNoSecrets() throws Exception {
        Path workspace = Files.createTempDirectory("fa-sync-state-");
        SyncStateStore store = new SyncStateStore(workspace);
        assertFalse(store.load().enabled());
        assertEquals(workspace.resolve("sync").resolve("sync-state.json").toAbsolutePath()
                .normalize(), store.stateFile());
        Map<String, SyncStateStore.PublishedSchedule> published = new LinkedHashMap<>();
        published.put("22222222-3333-4444-5555-666666666666",
                new SyncStateStore.PublishedSchedule(3, "abc123"));
        SyncStateStore.SyncState state = new SyncStateStore.SyncState(true,
                SyncTestHarness.WORKSPACE, SyncTestHarness.DEVICE_ID, 2, 41L,
                "2026-12-07T09:00:00Z", "2026-12-07T09:00:00Z", Boolean.TRUE, null,
                published, 4);

        store.save(state);
        SyncStateStore.SyncState loaded = store.load();

        assertTrue(loaded.enabled());
        assertEquals(SyncTestHarness.WORKSPACE, loaded.workspaceId());
        assertEquals(SyncTestHarness.DEVICE_ID, loaded.deviceId());
        assertEquals(2, loaded.keyVersion());
        assertEquals(41L, loaded.lastAckSeq());
        assertEquals(4, loaded.envelopeRevision());
        assertEquals(3, loaded.publishedSchedules().get(
                "22222222-3333-4444-5555-666666666666").revision());
        String text = Files.readString(store.stateFile(), StandardCharsets.UTF_8);
        assertFalse(text.contains("syncKey"), "状态文件不得包含同步密钥");
        assertFalse(text.contains("recovery"), "状态文件不得包含恢复凭据");
        assertFalse(text.contains("WMK"));
    }

    @Test
    void corruptStateIsTreatedAsDisabled() throws Exception {
        Path workspace = Files.createTempDirectory("fa-sync-corrupt-");
        SyncStateStore store = new SyncStateStore(workspace);
        store.save(new SyncStateStore.SyncState(true, SyncTestHarness.WORKSPACE,
                SyncTestHarness.DEVICE_ID, 1, 5L, null, null, true, null, Map.of(), 1));
        Files.writeString(store.stateFile(), "{not-json", StandardCharsets.UTF_8);
        SyncStateStore.SyncState loaded = store.load();
        assertFalse(loaded.enabled());
        assertEquals(0L, loaded.lastAckSeq());
    }

    @Test
    void envelopeIsStoredSeparatelyAndClearable() throws Exception {
        Path workspace = Files.createTempDirectory("fa-sync-envelope-");
        SyncStateStore store = new SyncStateStore(workspace);
        assertNull(store.loadEnvelope());
        store.saveEnvelope("{\"v\":1,\"ciphertext\":\"abc\"}");
        assertEquals("{\"v\":1,\"ciphertext\":\"abc\"}", store.loadEnvelope());
        assertTrue(Files.isRegularFile(store.envelopeFile()));
        store.clearEnvelope();
        assertNull(store.loadEnvelope());
        assertNull(store.loadEnvelope());
    }
}
