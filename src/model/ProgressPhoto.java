package model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import util.SimpleJson;

/**
 * 进度照片索引行（M3 PH-01）。
 *
 * <p>这是 <b>数据库索引模型</b>，不持有任何图片字节：原图与缩略图都以 AES-GCM 加密文件的形式
 * 存放在数据目录 {@code photos/vault/} 下，由 {@code service.PhotoVault} 加解密。
 * 模型只记录定位与元数据，因此可以安全地参与列表、时间轴与对比摘要。</p>
 *
 * <p>隐私约束：</p>
 * <ul>
 *   <li>{@code encryptedPath}/{@code thumbPath} 是相对数据目录的加密文件路径，绝不保存用户外部源文件路径；</li>
 *   <li>不包含也不推断体脂率、体型评分等人体价值判断，照片只作为用户自述进展的记录；</li>
 *   <li>照片默认仅本地保存，本包不提供任何外发能力。</li>
 * </ul>
 *
 * @param id            自增主键（未入库的新行为 0）
 * @param uuid          稳定 UUID，加密文件命名与删除都以它为准
 * @param date          照片归属日期（用户选择的日期，不是文件时间）
 * @param view          拍摄视角：正面/侧面/背面/其他
 * @param condition     拍摄条件（光线/角度/距离/备注），可空表示未记录
 * @param encryptedPath 原图加密文件相对路径（非空）
 * @param thumbPath     缩略图加密文件相对路径，可空
 * @param width         原图宽度（像素），未知为 null，不伪造
 * @param height        原图高度（像素），未知为 null，不伪造
 * @param sha256        原图明文字节 SHA-256（小写 hex），用于完整性核对
 * @param note          用户备注
 * @param createdAt     登记时间（UTC instant）
 * @param deletedAt     软删除时间；非 null 表示已标记删除
 */
public record ProgressPhoto(
        long id,
        String uuid,
        LocalDate date,
        View view,
        Condition condition,
        String encryptedPath,
        String thumbPath,
        Integer width,
        Integer height,
        String sha256,
        String note,
        Instant createdAt,
        Instant deletedAt) {

    /** 拍摄视角；数据库列名为 {@code view}（SQLite 关键字，写入时加双引号）。 */
    public enum View {
        /** 正面。 */
        FRONT("正面"),
        /** 侧面。 */
        SIDE("侧面"),
        /** 背面。 */
        BACK("背面"),
        /** 其他视角。 */
        OTHER("其他");

        private final String labelZh;

        View(String labelZh) {
            this.labelZh = labelZh;
        }

        /** 中文展示名（报告/时间轴用；不用于数据库存储）。 */
        public String labelZh() {
            return labelZh;
        }

        /**
         * 从数据库文本解析视角；未知取值抛 {@link IllegalArgumentException}，
         * 由存储层转换为明确的数据损坏异常，不静默降级为 OTHER。
         */
        public static View fromDb(String value) {
            if (value == null) {
                throw new IllegalArgumentException("照片视角为空");
            }
            String text = value.trim();
            for (View view : values()) {
                if (view.name().equals(text)) {
                    return view;
                }
            }
            throw new IllegalArgumentException("未知照片视角：" + text);
        }
    }

    /**
     * 拍摄条件（结构化 JSON，写入 {@code progress_photo.condition_json}）。
     *
     * <p>字段全部可空：用户没填就是未知，序列化为 JSON null，不伪造“良好光线/正角度”等默认值。
     * JSON 由本类手写生成、用 {@link SimpleJson} 解析，避免引入第三方依赖。</p>
     */
    public record Condition(String lighting, String angle, String distance, String note) {

        /** 全空条件：仅表示“用户未填写”，不是“条件正常”。 */
        public static final Condition EMPTY = new Condition(null, null, null, null);

        /** 是否所有字段都未知。 */
        public boolean isEmpty() {
            return lighting == null && angle == null && distance == null && note == null;
        }

        /** 序列化为 JSON 对象；字段缺失写 null。 */
        public String toJson() {
            StringBuilder json = new StringBuilder();
            json.append('{');
            appendField(json, "lighting", lighting, true);
            appendField(json, "angle", angle, false);
            appendField(json, "distance", distance, false);
            appendField(json, "note", note, false);
            json.append('}');
            return json.toString();
        }

        /**
         * 从 JSON 解析条件；{@code null}/空白返回 {@link #EMPTY}。
         * JSON 结构损坏抛 {@link IllegalArgumentException}（由存储层包装为明确异常）。
         */
        public static Condition fromJson(String json) {
            if (json == null || json.isBlank()) {
                return EMPTY;
            }
            Map<String, Object> object = SimpleJson.asObject(SimpleJson.parse(json));
            return new Condition(
                    textOrNull(SimpleJson.string(object, "lighting")),
                    textOrNull(SimpleJson.string(object, "angle")),
                    textOrNull(SimpleJson.string(object, "distance")),
                    textOrNull(SimpleJson.string(object, "note")));
        }

        /** 人类可读摘要（时间轴/对比窗口）；全空时明确写“未记录”。 */
        public String summary() {
            List<String> parts = new ArrayList<>();
            if (lighting != null) {
                parts.add("光线：" + lighting);
            }
            if (angle != null) {
                parts.add("角度：" + angle);
            }
            if (distance != null) {
                parts.add("距离：" + distance);
            }
            if (note != null) {
                parts.add("备注：" + note);
            }
            return parts.isEmpty() ? "未记录拍摄条件" : String.join("；", parts);
        }

        private static void appendField(StringBuilder json, String name, String value, boolean first) {
            if (!first) {
                json.append(',');
            }
            appendJsonString(json, name);
            json.append(':');
            if (value == null) {
                json.append("null");
            } else {
                appendJsonString(json, value);
            }
        }

        /** 按 JSON 规范转义字符串；控制字符写成 JSON 的 u00XX 转义序列。 */
        private static void appendJsonString(StringBuilder json, String value) {
            json.append('"');
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"' -> json.append("\\\"");
                    case '\\' -> json.append("\\\\");
                    case '\n' -> json.append("\\n");
                    case '\r' -> json.append("\\r");
                    case '\t' -> json.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            json.append(String.format("\\u%04x", (int) c));
                        } else {
                            json.append(c);
                        }
                    }
                }
            }
            json.append('"');
        }

        private static String textOrNull(String value) {
            return value == null || value.isBlank() ? null : value;
        }
    }

    /** 紧凑构造器：索引行必须有 uuid/日期/视角/加密路径/登记时间，缺一即数据损坏。 */
    public ProgressPhoto {
        if (uuid == null || uuid.isBlank()) {
            throw new IllegalArgumentException("照片 uuid 不能为空");
        }
        uuid = uuid.trim();
        if (date == null) {
            throw new IllegalArgumentException("照片日期不能为空");
        }
        if (view == null) {
            throw new IllegalArgumentException("照片视角不能为空");
        }
        if (encryptedPath == null || encryptedPath.isBlank()) {
            throw new IllegalArgumentException("照片加密文件路径不能为空");
        }
        encryptedPath = encryptedPath.trim();
        if (createdAt == null) {
            throw new IllegalArgumentException("照片登记时间不能为空");
        }
    }

    /** 写入后拿到自增主键的新记录。 */
    public ProgressPhoto withId(long newId) {
        return new ProgressPhoto(newId, uuid, date, view, condition, encryptedPath, thumbPath,
                width, height, sha256, note, createdAt, deletedAt);
    }

    /** 软删除标记后的新记录（文件仍可能保留，供清理流程处理）。 */
    public ProgressPhoto withDeletedAt(Instant deletedAt) {
        return new ProgressPhoto(id, uuid, date, view, condition, encryptedPath, thumbPath,
                width, height, sha256, note, createdAt, deletedAt);
    }

    /** 是否已标记删除。 */
    public boolean deleted() {
        return deletedAt != null;
    }

    /** 一句话摘要：日期 + 视角 + 拍摄条件（不含图片内容）。 */
    public String summary() {
        String conditionText = condition == null ? "未记录拍摄条件" : condition.summary();
        return date + " " + view.labelZh() + "；" + conditionText;
    }

    /** 条件 JSON（可空条件返回 null，不伪造空对象）。 */
    public static String conditionJson(Condition condition) {
        return condition == null ? null : condition.toJson();
    }
}
