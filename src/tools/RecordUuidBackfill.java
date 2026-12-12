package tools;

import application.data.RecordUuidBackfillService;
import intelligence.JsonText;
import storage.Database;
import util.StoragePaths;

import java.nio.file.Path;
import java.util.List;

/**
 * 3.3 硬化 A 维护工具：为旧 training_record 回填缺失 UUID。
 *
 * <p>默认只做隔离演练（一致性备份 + 临时库回填校验，真实库不变）；只有显式传入
 * {@code --execute} 才会在复核演练结果后回填真实库。输出固定 JSON，便于脚本与人工审计。</p>
 *
 * <pre>
 * java -cp ... tools.RecordUuidBackfill             # 演练
 * java -cp ... tools.RecordUuidBackfill --execute   # 演练通过后回填真实库
 * </pre>
 */
public final class RecordUuidBackfill {

    private static final String MODE_REHEARSE = "REHEARSE";
    private static final String MODE_EXECUTE = "EXECUTE";

    private RecordUuidBackfill() {
    }

    public static void main(String[] args) {
        List<String> arguments = args == null ? List.of() : List.of(args);
        if (arguments.contains("--help") || arguments.contains("-h")) {
            System.out.println("用法：tools.RecordUuidBackfill [--execute]");
            System.out.println("默认只演练（备份 + 临时库校验），真实库不变；--execute 才回填真实库。");
            return;
        }
        boolean execute = arguments.contains("--execute") || arguments.contains("-execute");
        Database.initialize();
        RecordUuidBackfillService service = new RecordUuidBackfillService();
        System.out.println("DB=" + StoragePaths.dbPath());
        System.out.println("SCHEMA=" + Database.getSchemaVersion());
        RecordUuidBackfillService.Rehearsal rehearsal = service.rehearse();
        System.out.println(toJson(MODE_REHEARSE, rehearsal, null));
        if (!execute) {
            System.out.println("RESULT=REHEARSE_ONLY");
            System.out.println("说明：真实库未修改。确认备份可用后，显式加 --execute 才会回填真实数据。");
            return;
        }
        RecordUuidBackfillService.Result result = service.execute(rehearsal);
        System.out.println(toJson(MODE_EXECUTE, rehearsal, result));
        System.out.println("RESULT=EXECUTED");
    }

    private static String toJson(String mode, RecordUuidBackfillService.Rehearsal rehearsal,
                                 RecordUuidBackfillService.Result result) {
        JsonText.ObjectBuilder json = JsonText.object()
                .field("mode", JsonText.quote(mode))
                .field("rehearsalId", JsonText.quote(rehearsal.rehearsalId()))
                .field("missingRows", Integer.toString(rehearsal.missingRows()))
                .field("backup", JsonText.quote(path(rehearsal.backup())))
                .field("rehearsalDb", JsonText.quote(path(rehearsal.rehearsalDb())))
                .field("checksum", JsonText.quote(rehearsal.checksum()))
                .field("realDataModified", JsonText.bool(result != null))
                .field("detail", rehearsal.detailJson());
        if (result != null) {
            json.field("updated", Integer.toString(result.updated()));
        }
        return "STATS=" + json.build();
    }

    private static String path(Path path) {
        return path == null ? "" : path.toString();
    }
}
