/**
 * 客户端加密备份基础库（FitnessAnalyzer 3.5-A）。
 *
 * <h2>目标与威胁模型</h2>
 * <p>本包把本地完整备份加密后交给云盘/对象存储，并支持“只用恢复凭据”在另一台设备
 * 解出备份密钥。信任边界与云令牌存储一致：保护的是“密文不以明文落盘、恢复凭据错误
 * 无法解密”；不防御同一 Windows 用户权限下的恶意进程（它可以调用 DPAPI 解密本机密钥库），
 * 也不防御已经拿到恢复凭据的攻击者。恢复凭据本身必须与备份分开保管。</p>
 *
 * <h2>密钥层次</h2>
 * <ul>
 *   <li><b>WMK</b>（WorkSpace Master Key，32B）：工作区长期主密钥，轮换 DEK 时不变。</li>
 *   <li><b>DEK</b>（32B）：备份数据密钥，AES-256-GCM 分块加密容器；每次 rotate 更新，
 *       旧 DEK 保留以解密旧备份。</li>
 *   <li><b>KEK</b>（32B，仅内存）：由恢复凭据经 PBKDF2-HMAC-SHA256（210000 次、16B salt）
 *       派生，用于包裹 WMK+DEK；使用后立即清零。</li>
 *   <li><b>DPAPI</b>：{@link application.backup.crypto.LocalKeyProtector} 的生产实现把
 *       WMK/DEK JSON 用 Windows DPAPI CurrentUser + 独立 entropy 加密后写本机文件。</li>
 * </ul>
 *
 * <h2>持久化格式</h2>
 * <ul>
 *   <li><b>本机密钥库</b>：{@code <dataRoot>/backup-keys/<workspaceId>/keys.bin}，
 *       magic {@code FABK-KS1} + 4B 大端长度 + protector 密文；明文 JSON 绝不落盘。</li>
 *   <li><b>恢复信封</b>：包含 PBKDF2/AES-GCM 参数、salt、nonce、AAD 与密文的 JSON 记录，
 *       可随备份上传；没有恢复凭据无法解出密钥。</li>
 *   <li><b>备份容器</b>：magic {@code FABK} + 版本 + 头 JSON + GCM 分块密文；头部含
 *       分块数、明文/密文长度、明文字节 SHA-256，用于端到端完整性校验。</li>
 * </ul>
 *
 * <h2>失败闭合与日志</h2>
 * <p>所有失败都抛 {@link application.backup.crypto.BackupCryptoException}，携带稳定的
 * {@code Code} 分类；消息只描述动作，不包含密钥、恢复凭据、明文、DPAPI blob 或密文片段。
 * 密钥数组用后清零；临时文件写完后原子 move；损坏文件不会被静默重建。</p>
 */
package application.backup.crypto;
