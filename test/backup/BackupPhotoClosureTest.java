package backup;

import static backup.BackupSecurityFixture.ORPHAN_PHOTO_MARKER;
import static backup.BackupSecurityFixture.REFERENCED_PHOTO_MARKER;
import static backup.BackupSecurityFixture.REFERENCED_THUMB_MARKER;
import static backup.BackupSecurityFixture.SOFT_DELETED_PHOTO_MARKER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.backup.BackupException;
import application.backup.BackupFileEntry;
import application.backup.BackupScope;
import application.backup.BackupSnapshotService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A2 照片引用闭包：只复制授权范围内实际引用的加密照片/缩略图/密钥，
 * 未引用对象、软删除对象、库外路径、跨工作区路径都不得进入备份。
 */
class BackupPhotoClosureTest {

    @TempDir
    Path temp;

    private BackupSecurityFixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        fixture = BackupSecurityFixture.create(temp);
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    @Test
    void unreferencedAndSoftDeletedVaultFilesNeverEnterTheBackup() throws Exception {
        fixture.seedPhotos();
        BackupSnapshotService.BackupSnapshot snapshot = fixture.snapshot(
                new BackupScope(true, false, false));
        try {
            assertEquals(1, BackupSecurityFixture.count(snapshot.databaseFile(),
                    "progress_photo"));
            assertTrue(snapshot.manifest().photoKeyIncluded());
            assertEquals(Set.of("photos/vault/photo-1.fapv",
                    "photos/vault/photo-1.thumb.fapv", "secrets/photo.key"),
                    BackupSecurityFixture.relativeFiles(snapshot.filesDir()));
            BackupSecurityFixture.assertTreeFreeOf(snapshot.filesDir(),
                    ORPHAN_PHOTO_MARKER, SOFT_DELETED_PHOTO_MARKER);
            BackupSecurityFixture.assertTreeContains(snapshot.filesDir(),
                    REFERENCED_PHOTO_MARKER);
            BackupSecurityFixture.assertTreeContains(snapshot.filesDir(),
                    REFERENCED_THUMB_MARKER);
            Set<String> photoPaths = new TreeSet<>();
            for (BackupFileEntry entry : snapshot.manifest().entries()) {
                if (entry.kind() != BackupFileEntry.Kind.DATABASE) {
                    photoPaths.add(entry.path());
                }
            }
            assertEquals(Set.of("files/photos/vault/photo-1.fapv",
                    "files/photos/vault/photo-1.thumb.fapv",
                    "files/secrets/photo.key"), photoPaths);
        } finally {
            snapshot.deleteStaging();
        }
    }

    @Test
    void photoKeyIsNotIncludedWithoutAnyReferencedPhoto() throws Exception {
        fixture.seedPhotos();
        fixture.exec("DELETE FROM progress_photo");
        BackupSnapshotService.BackupSnapshot snapshot = fixture.snapshot(
                new BackupScope(true, false, false));
        try {
            assertFalse(snapshot.manifest().photoKeyIncluded());
            assertTrue(BackupSecurityFixture.relativeFiles(snapshot.filesDir()).isEmpty());
            for (BackupFileEntry entry : snapshot.manifest().entries()) {
                assertEquals(BackupFileEntry.Kind.DATABASE, entry.kind());
            }
        } finally {
            snapshot.deleteStaging();
        }
    }

    @Test
    void missingReferencedPhotoFailsClosedWithoutEchoingThePath() throws Exception {
        fixture.seedPhotos();
        Files.delete(fixture.workspaceDir.resolve("photos/vault/photo-1.fapv"));
        BackupException failure = assertThrows(BackupException.class, () ->
                fixture.snapshot(new BackupScope(true, false, false)));
        assertEquals(BackupException.Code.INTEGRITY_FAILED, failure.code());
        assertFalse(failure.getMessage().contains("photo-1"));
    }

    @Test
    void missingPhotoKeyFailsClosedWhenPhotosAreReferenced() throws Exception {
        fixture.seedPhotos();
        Files.delete(fixture.workspaceDir.resolve("vault/photo.key"));
        BackupException failure = assertThrows(BackupException.class, () ->
                fixture.snapshot(new BackupScope(true, false, false)));
        assertEquals(BackupException.Code.INTEGRITY_FAILED, failure.code());
        assertFalse(failure.getMessage().contains("FAPK"));
    }

    @Test
    void crossWorkspaceAndOutOfVaultReferencesAreRejected() throws Exception {
        fixture.seedPhotos();
        Files.createDirectories(fixture.dataRoot.resolve("workspaces/ws-other/photos/vault"));
        Files.writeString(fixture.dataRoot.resolve(
                "workspaces/ws-other/photos/vault/other.fapv"), "other");
        fixture.exec("INSERT INTO progress_photo(uuid,photo_date,\"view\",encrypted_path,"
                + "created_at) VALUES('evil-1','2026-12-01','FRONT',"
                + "'../ws-other/photos/vault/other.fapv','2026-12-01T00:00:00Z')");
        BackupException traversal = assertThrows(BackupException.class, () ->
                fixture.snapshot(new BackupScope(true, false, false)));
        assertEquals(BackupException.Code.INTEGRITY_FAILED, traversal.code());
        assertFalse(traversal.getMessage().contains("ws-other"));

        fixture.exec("DELETE FROM progress_photo WHERE uuid='evil-1'");
        fixture.exec("INSERT INTO progress_photo(uuid,photo_date,\"view\",encrypted_path,"
                + "created_at) VALUES('evil-2','2026-12-01','FRONT',"
                + "'photos/legacy-plan/old.jpg','2026-12-01T00:00:00Z')");
        BackupException outside = assertThrows(BackupException.class, () ->
                fixture.snapshot(new BackupScope(true, false, false)));
        assertEquals(BackupException.Code.INTEGRITY_FAILED, outside.code());

        fixture.exec("DELETE FROM progress_photo WHERE uuid='evil-2'");
        fixture.exec("INSERT INTO progress_photo(uuid,photo_date,\"view\",encrypted_path,"
                + "created_at) VALUES('evil-3','2026-12-01','FRONT',"
                + "'C:/Windows/win.ini','2026-12-01T00:00:00Z')");
        BackupException absolute = assertThrows(BackupException.class, () ->
                fixture.snapshot(new BackupScope(true, false, false)));
        assertEquals(BackupException.Code.INTEGRITY_FAILED, absolute.code());
    }

    @Test
    void duplicateReferencesAreDeduplicated() throws Exception {
        fixture.seedPhotos();
        fixture.exec("INSERT INTO progress_photo(uuid,photo_date,\"view\",encrypted_path,"
                + "thumb_path,created_at) VALUES('photo-dup','2026-12-02','SIDE',"
                + "'photos/vault/photo-1.fapv','photos/vault/photo-1.thumb.fapv',"
                + "'2026-12-02T00:00:00Z')");
        BackupSnapshotService.BackupSnapshot snapshot = fixture.snapshot(
                new BackupScope(true, false, false));
        try {
            long photos = snapshot.manifest().entries().stream()
                    .filter(entry -> entry.kind() == BackupFileEntry.Kind.PHOTO).count();
            assertEquals(2, photos);
            assertEquals(Set.of("photos/vault/photo-1.fapv",
                    "photos/vault/photo-1.thumb.fapv", "secrets/photo.key"),
                    BackupSecurityFixture.relativeFiles(snapshot.filesDir()));
        } finally {
            snapshot.deleteStaging();
        }
    }
}
