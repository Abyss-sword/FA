package api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 3.4-A：LAN 设备令牌绑定工作区、旧记录迁移与跨工作区拒绝。 */
class ApiWorkspaceBindingTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("令牌写入工作区 id/名称并落盘；同工作区重启后仍可用")
    void issueBindsWorkspaceAndPersists() throws Exception {
        ApiDeviceTokenStore store = new ApiDeviceTokenStore(tempDir, "ws-a", "工作区 A");
        assertTrue(store.workspaceBound());
        ApiDeviceTokenStore.IssuedToken issued = store.issue("Pixel", Duration.ofHours(1));
        assertEquals("ws-a", issued.device().workspaceId(), "新设备必须绑定创建它的工作区");
        assertEquals("工作区 A", issued.device().workspaceName());
        assertTrue(issued.device().boundToWorkspace());

        ApiDeviceTokenStore sameWorkspace = new ApiDeviceTokenStore(tempDir, "ws-a", "工作区 A");
        ApiDevice validated = sameWorkspace.validate(issued.token()).orElseThrow();
        assertEquals("ws-a", validated.workspaceId());
        assertEquals("工作区 A", validated.workspaceName());

        String json = Files.readString(store.file());
        assertTrue(json.contains("\"workspaceId\":\"ws-a\""), json);
        assertTrue(json.contains("\"workspaceName\":\"工作区 A\""), json);
        assertFalse(json.contains(issued.token()), "令牌明文不能落盘");
    }

    @Test
    @DisplayName("其他工作区的令牌必须拒绝，且不能通过重新校验改写归属")
    void rejectsTokenFromAnotherWorkspace() {
        ApiDeviceTokenStore storeA = new ApiDeviceTokenStore(tempDir, "ws-a", "工作区 A");
        ApiDeviceTokenStore.IssuedToken issued = storeA.issue("Pixel", Duration.ofHours(1));

        ApiDeviceTokenStore storeB = new ApiDeviceTokenStore(tempDir, "ws-b", "工作区 B");
        assertTrue(storeB.validate(issued.token()).isEmpty(), "跨工作区令牌必须拒绝");
        assertEquals(1, storeB.list().size(), "拒绝校验不应删除或伪造设备记录");
        assertEquals("ws-a", storeB.list().get(0).workspaceId(), "归属不能被 B 覆盖");
        assertTrue(storeA.validate(issued.token()).isPresent(), "原工作区令牌仍有效");
    }

    @Test
    @DisplayName("旧 devices.json（无 workspaceId）在首次成功校验后迁移到当前工作区")
    void legacyRecordMigratesOnFirstValidate() throws Exception {
        ApiDeviceTokenStore legacy = new ApiDeviceTokenStore(tempDir);
        assertFalse(legacy.workspaceBound());
        ApiDeviceTokenStore.IssuedToken issued = legacy.issue("Old Phone", Duration.ofHours(1));
        assertNull(issued.device().workspaceId(), "未绑定工作区的 store 保持旧格式");
        assertFalse(Files.readString(legacy.file()).contains("workspaceId"), "旧格式不写工作区字段");

        ApiDeviceTokenStore bound = new ApiDeviceTokenStore(tempDir, "ws-a", "工作区 A");
        ApiDevice migrated = bound.validate(issued.token()).orElseThrow();
        assertEquals("ws-a", migrated.workspaceId());
        assertEquals("工作区 A", migrated.workspaceName());
        assertTrue(Files.readString(bound.file()).contains("\"workspaceId\":\"ws-a\""),
                "迁移必须立即落盘");

        ApiDeviceTokenStore reloaded = new ApiDeviceTokenStore(tempDir, "ws-a", "工作区 A");
        assertTrue(reloaded.validate(issued.token()).isPresent(), "迁移后同工作区仍可用");
        ApiDeviceTokenStore other = new ApiDeviceTokenStore(tempDir, "ws-b", "工作区 B");
        assertTrue(other.validate(issued.token()).isEmpty(), "迁移后归属已固定，不能再被 B 使用");
    }

    @Test
    @DisplayName("未绑定工作区的 store（测试/headless/legacy 兼容）保持 3.3 行为")
    void unboundStoreKeepsLegacyBehavior() throws Exception {
        ApiDeviceTokenStore store = new ApiDeviceTokenStore(tempDir);
        assertNull(store.workspaceId());
        assertNull(store.workspaceName());
        ApiDeviceTokenStore.IssuedToken issued = store.issue("Phone", Duration.ofHours(1));
        assertTrue(store.validate(issued.token()).isPresent());
        String json = Files.readString(store.file());
        assertFalse(json.contains("workspaceId"), "旧行为不应凭空写入工作区字段");
        assertFalse(json.contains("workspaceName"));

        ApiDeviceTokenStore reloaded = new ApiDeviceTokenStore(tempDir);
        ApiDevice device = reloaded.validate(issued.token()).orElseThrow();
        assertNull(device.workspaceId());
        assertFalse(device.boundToWorkspace());
    }

    @Test
    @DisplayName("ApiDevice 保留旧 7 参构造器与访问器，新增字段可空")
    void apiDeviceKeepsOldConstructorCompatible() {
        Instant now = Instant.now();
        ApiDevice legacy = new ApiDevice("dev-1", "Phone", Set.of("today"), now, now,
                now.plusSeconds(60), false);
        assertNull(legacy.workspaceId());
        assertNull(legacy.workspaceName());
        assertFalse(legacy.boundToWorkspace());
        assertTrue(legacy.active(now));
        assertTrue(legacy.hasScope("today"));

        ApiDevice bound = new ApiDevice("dev-2", "Phone", Set.of("today"), now, now,
                now.plusSeconds(60), false, "  ws-a  ", " 工作区 A ");
        assertEquals("ws-a", bound.workspaceId(), "空白必须归一化为 null/trim");
        assertEquals("工作区 A", bound.workspaceName());
        assertTrue(bound.boundToWorkspace());
    }

    @Test
    @DisplayName("配对状态携带目标工作区；配对成功设备写入同一工作区")
    void pairingCodeCarriesWorkspace() {
        ApiDeviceTokenStore store = new ApiDeviceTokenStore(tempDir, "ws-a", "工作区 A");
        ApiPairingService pairing = new ApiPairingService(store, Duration.ofMinutes(5), 3,
                Duration.ofHours(1));
        ApiPairingService.PairingCode code = pairing.start();
        assertEquals("ws-a", code.workspaceId());
        assertEquals("工作区 A", code.workspaceName());

        ApiDeviceTokenStore.IssuedToken issued = pairing.pair(code.code(), "Phone");
        assertEquals("ws-a", issued.device().workspaceId());
        assertEquals("工作区 A", issued.device().workspaceName());
        assertTrue(store.validate(issued.token()).isPresent());
    }
}
