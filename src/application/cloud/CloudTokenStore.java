package application.cloud;

import java.util.Optional;

/**
 * 云令牌存储抽象。
 *
 * <p>生产实现必须使用 Windows 安全凭据存储（Credential Manager 或 DPAPI 加密适配器）；
 * 测试可使用内存实现，但不得把令牌写入仓库/工作区目录。所有实现都必须可删除、可覆盖、
 * 不可明文落盘（测试断言文件/数据库/日志中不存在刷新令牌）。</p>
 */
public interface CloudTokenStore {

    /** 安全存储是否可用（例如 Windows 凭据 API 调用失败时返回 false）。 */
    boolean available();

    /** 人类可读的适配器名称（不得包含令牌）。 */
    String adapterName();

    /** 按账号键保存/覆盖令牌；accountKey 由 issuer+subject 派生，不能为空。 */
    void save(String accountKey, CloudTokens tokens);

    Optional<CloudTokens> load(String accountKey);

    /** 删除账号令牌；不存在时静默成功。 */
    void delete(String accountKey);
}