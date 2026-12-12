/**
 * Windows 安全凭据存储适配（3.4-B 引入，3.4-C C5 优化；CloudTokenStore 生产实现）。
 *
 * <h2>实现选择：DPAPI 当前用户加密文件，而不是 Credential Manager</h2>
 * <p>Windows Credential Manager 的通用凭据 blob 上限是 5×512 = 2560 字节
 * （CRED_MAX_CREDENTIAL_BLOB_SIZE）。一套 OIDC 令牌（access + refresh + id token）
 * 很容易超过该上限，用 Credential Manager 必须拆成多条记录：覆盖/轮换不再是单次原子操作，
 * 登出或崩溃时可能只删掉一部分，清理与枚举逻辑也更复杂。因此本适配器选择
 * Windows DPAPI（{@code ProtectedData}，{@code DataProtectionScope.CurrentUser}）
 * 加密后写入单文件：大小不受限、一次原子替换、一条命令删除。
 * 两者都绑定当前 Windows 用户登录凭据；DPAPI 文件不是硬件保险箱，
 * 同一用户权限下的恶意进程仍可调用 DPAPI 解密——这是与 Credential Manager
 * 相同的信任边界。安全目标是：令牌不以明文落盘、不进备份、不进日志。</p>
 *
 * <h2>常驻 DPAPI worker（3.4-C C5 性能优化）</h2>
 * <p>3.4-B 的适配器每次 save/load 都启动一次 PowerShell（实测约 2.1-2.4 秒/次），
 * 登录/刷新体验差。现在改为进程内常驻 worker：</p>
 * <ul>
 *   <li>冷启动一次 {@code powershell.exe -NoProfile -NonInteractive} 并加载
 *       {@code System.Security}，之后复用 {@code ProtectedData}；实测本机冷启动约 2-3 秒，
 *       热路径 save 通常 10-100ms、load 约 3-10ms（目标平均 ≤500ms）。</li>
 *   <li>请求/响应走 stdin/stdout 的 ASCII 单行协议（{@code P|U <seq> <base64>} →
 *       {@code OK <seq> <base64>}/{@code ERR <seq>}），响应按序号匹配；
 *       并发 save/load 在进程内串行化，不会串包或写坏文件。</li>
 *   <li>worker 空闲 2 分钟后自动退出；子进程崩溃/管道断开后下一次调用自动重建并重试一次；
 *       JVM 正常退出时 shutdown hook 关闭 worker，不残留 PowerShell 进程。</li>
 *   <li>安全约束不降级：令牌明文仍只经子进程 stdin/stdout 传递，不进 argv、环境变量、
 *       临时文件或日志；DPAPI CurrentUser + 应用 entropy 不变；没有明文回退路径。</li>
 * </ul>
 *
 * <h2>存储位置与格式</h2>
 * <ul>
 *   <li>默认目录：{@code %LOCALAPPDATA%/FitnessAnalyzer/cloud-identity/}（本机、非漫游）。</li>
 *   <li>文件名：{@code SHA-256(accountKey)} + {@code .bin}；文件名与内容都不包含账号或令牌明文。</li>
 *   <li>文件内容：DPAPI(CurrentUser, 应用 entropy) 加密的二进制 blob；内部载荷只经 PowerShell
 *       stdin/stdout 传递，从不明文落盘。</li>
 *   <li>写入：同目录临时文件 + fsync + 原子 rename；删除：单文件删除（不存在时静默成功）。</li>
 *   <li>目录/文件 ACL：尝试收紧为当前 Windows 用户（DPAPI 之外的第二道防线）；收紧失败不影响
 *       机密性，也绝不会把令牌变成明文。</li>
 * </ul>
 *
 * <h2>失败闭合</h2>
 * <p>非 Windows、找不到 PowerShell、DPAPI 调用失败时 {@code available()} 返回 false；
 * {@code save} 抛 {@link application.cloud.credentials.CloudTokenStorageException} 且不落任何文件，
 * {@code load} 返回 {@code Optional.empty()}。本适配器没有任何明文回退路径。
 * 异常消息只含固定文案和退出码，不含令牌、DPAPI 明文或 PowerShell 输出。</p>
 *
 * <h2>测试注入</h2>
 * <ul>
 *   <li>{@code -DFA_CLOUD_TOKEN_DIR=<临时目录>}：覆盖令牌目录（测试/受控部署）。</li>
 *   <li>{@code -DFA_CLOUD_DPAPI_POWERSHELL=<可执行文件>}：覆盖 PowerShell 路径（故障注入）。</li>
 * </ul>
 * <p>生产环境不设置这两个属性，默认目录固定为 LOCALAPPDATA，不会被工作区切换或
 * {@code -Dfitnessanalyzer.dataDir} 带进工作区。</p>
 */
package application.cloud.credentials;
