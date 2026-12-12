/**
 * 云 API 客户端与设备会话契约（3.4-C）。
 *
 * <p><strong>不要混淆三类凭据：</strong></p>
 * <ol>
 *   <li><strong>LAN API 设备令牌</strong>：{@code api.ApiDeviceTokenStore} 管理桌面端
 *       {@code /api/*} 本地 HTTP 服务的配对令牌（devices.json 只存 SHA-256 指纹，绑定本地
 *       工作区）。它只在本机 LAN 内使用，与云端账号/设备无关；{@code X-Device-Key}
 *       不是这个令牌，也不能用 LAN 令牌代替。</li>
 *   <li><strong>云设备会话</strong>：服务端 {@code fa_device.device_key}（客户端生成的稳定
 *       UUID）+ {@code fa_device_session}（JWT {@code sid}/{@code sub}、workspace、state、
 *       last_seen、expires）。工作区范围云 API 要求 {@code X-Device-Key}；无/撤销/过期会话
 *       返回 403 {@code device_not_active}。撤销设备会通过 Keycloak Admin API 终止该 sid，
 *       使 refresh 返回 {@code invalid_grant}。</li>
 *   <li><strong>OIDC 令牌</strong>：access/refresh token 由 {@code CloudSessionManager} 持有，
 *       只经 {@link application.cloud.api.CloudApiClient.AccessTokenSource} 以内存租约形式
 *       提供给本客户端；它们绝不写入 {@code fa_device_session}、日志或设备键。</li>
 * </ol>
 *
 * <p><strong>设备与会话契约：</strong></p>
 * <ul>
 *   <li>设备键由客户端生成一次并持久化；同一 (account, workspace, deviceKey) 的重复登记
 *       幂等，返回同一 device/session；同一设备的新登录会产生新的 session 行。</li>
 *   <li>{@code POST /v1/workspaces/{id}/devices} 请求体为
 *       {@code {deviceKey,name,platform}}，响应含
 *       {@code deviceId/deviceKey/sessionId/state}（以及 workspaceId/name/platform/
 *       deviceCreated/sessionCreated/deviceReactivated）。</li>
 *   <li>{@code POST} 登记与 {@code DELETE} 撤销端点不要求 {@code X-Device-Key}：前者是
 *       首次引导，后者必须能在设备已撤销后仍可幂等重试；其余工作区端点均要求该头。</li>
 *   <li>{@link application.cloud.api.CloudApiClient#withDeviceKey(String)} 注入固定键，
 *       {@link application.cloud.api.CloudApiClient#withDeviceKeySource} 提供回调；未配置时
 *       请求按旧格式发送并由服务端明确拒绝（403/400），不会假装成功。</li>
 * </ul>
 */
package application.cloud.api;
