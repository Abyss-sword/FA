package application.backup.crypto;

/**
 * 本机备份密钥保护器抽象：把密钥库 JSON 封装成只能在本机当前用户下解开的 blob。
 *
 * <p>安全契约：</p>
 * <ul>
 *   <li>{@link #available()} 为 false 时，{@link #protect(byte[])}/{@link #unprotect(byte[])}
 *       必须抛 {@link BackupCryptoException}（{@code Code.KEY_STORE_UNAVAILABLE}），
 *       绝不允许返回明文或空数组冒充成功。</li>
 *   <li>实现必须失败闭合：任何底层错误都应抛异常，调用方不能拿到未受保护的字节。</li>
 *   <li>实现不得打印、记录或把输入输出写进异常消息。</li>
 * </ul>
 *
 * <p>生产实现为 {@code application.cloud.credentials.WindowsDpapiKeyProtector}（DPAPI CurrentUser）；
 * 单元测试使用内存假实现，不依赖真实 DPAPI。</p>
 */
public interface LocalKeyProtector {

    /** 本机保护器当前是否真实可用；false 表示必须拒绝所有读写。 */
    boolean available();

    /** 人类可读适配器名；不得包含任何密钥材料。 */
    String name();

    /** 加密任意明文；失败必须抛异常，绝不返回明文。 */
    byte[] protect(byte[] plaintext);

    /** 解密 {@link #protect(byte[])} 产生的 blob；失败必须抛异常，绝不返回明文回退。 */
    byte[] unprotect(byte[] blob);
}
