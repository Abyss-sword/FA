/**
 * 3.5-B Lite 桌面同步：独立同步用途密钥（HKDF）、记录信封（AES-256-GCM）、
 * SCHEDULE 发布、SESSION 导入、同步状态与自动同步编排。
 *
 * <p>安全边界：同步密钥由工作区主密钥 HKDF 派生，不落盘；本地状态文件只记录
 * 开关、游标、设备键与已发布 revision 摘要，不包含密钥或恢复凭据。
 * 服务端只保存密文和不可解析的 opaque payload。</p>
 */
package application.sync;
