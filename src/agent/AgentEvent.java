package agent;

import intelligence.JsonText;

import java.time.Instant;
import java.util.UUID;

/**
 * 一次 Agent 运行对外发出的事件（NFR-07、§3.6）。
 *
 * <p>事件类型顺序约定：{@link Type#START} 之后可以有任意多个 {@link Type#DELTA}、
 * {@link Type#TOOL_CALL}/{@link Type#TOOL_RESULT}/{@link Type#PROPOSAL}，最终以
 * {@link Type#DONE}（成功）或 {@link Type#ERROR}（失败）结束；用户取消时由网关发出
 * {@link Type#CANCELLED}，此后迟到事件一律丢弃。</p>
 *
 * <p>本记录是纯数据：{@code payloadJson} 保存与该事件相关的结构化 JSON（可为 null），
 * 不包含 API Key、照片路径或完整健康数据正文。</p>
 *
 * @param eventId   事件唯一 id
 * @param sessionId 所属会话（由 AgentGateway 生成）
 * @param type      事件类型
 * @param text      展示文本（DELTA 为增量文本，其余可为摘要）
 * @param toolName  工具名；非工具事件为 null
 * @param payloadJson 结构化负载 JSON 文本（可为 null）
 * @param at        事件时间（ISO-8601）
 */
public record AgentEvent(String eventId, String sessionId, Type type, String text,
                         String toolName, String payloadJson, String at) {

    /** Agent 事件类型。 */
    public enum Type {
        /** 运行开始。 */
        START,
        /** 增量文本（离线运行时的分块输出；在线运行时为整段伪流式）。 */
        DELTA,
        /** 运行时请求调用白名单工具。 */
        TOOL_CALL,
        /** 工具调用返回结果。 */
        TOOL_RESULT,
        /** 已创建等待用户确认的提案（未写业务数据）。 */
        PROPOSAL,
        /** 运行失败（终态）。 */
        ERROR,
        /** 运行成功结束（终态）。 */
        DONE,
        /** 用户取消（终态，由网关发出）。 */
        CANCELLED
    }

    public AgentEvent {
        type = java.util.Objects.requireNonNull(type, "事件类型不能为空");
        eventId = eventId == null || eventId.isBlank() ? UUID.randomUUID().toString() : eventId.trim();
        at = at == null || at.isBlank() ? Instant.now().toString() : at;
    }

    /** 便捷工厂：自动生成 eventId 与时间。 */
    public static AgentEvent of(String sessionId, Type type, String text, String toolName,
                                String payloadJson) {
        return new AgentEvent(UUID.randomUUID().toString(), sessionId, type, text, toolName,
                payloadJson, Instant.now().toString());
    }

    /** 便捷工厂：无工具、无负载。 */
    public static AgentEvent of(String sessionId, Type type, String text) {
        return of(sessionId, type, text, null, null);
    }

    /** 是否为终态事件。 */
    public boolean terminal() {
        return type == Type.DONE || type == Type.ERROR || type == Type.CANCELLED;
    }

    /** 序列化为稳定字段顺序的 JSON；payloadJson 按字符串嵌入（调用方可再次解析）。 */
    public String toJson() {
        return JsonText.object()
                .string("eventId", eventId)
                .string("sessionId", sessionId)
                .string("type", type.name())
                .string("text", text)
                .string("toolName", toolName)
                .string("payloadJson", payloadJson)
                .string("at", at)
                .build();
    }
}
