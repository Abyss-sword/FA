package application.cloud.oidc;

import java.net.URI;
import java.util.Objects;
import java.util.Set;

/**
 * OIDC discovery 结果中本项目需要的字段。
 *
 * @param issuer                规范化 issuer（与 discovery 返回严格一致）
 * @param authorizationEndpoint 授权端点
 * @param tokenEndpoint         token 端点
 * @param jwksUri               JWKS 地址
 * @param endSessionEndpoint    可选：RP-Initiated Logout 端点
 * @param revocationEndpoint    可选：token revocation 端点
 * @param idTokenSigningAlgs    服务端声明的 ID Token 签名算法（空集表示未声明）
 * @param codeChallengeMethods  服务端声明的 PKCE 方法（空集表示未声明）
 */
public record OidcProviderMetadata(
        URI issuer,
        URI authorizationEndpoint,
        URI tokenEndpoint,
        URI jwksUri,
        URI endSessionEndpoint,
        URI revocationEndpoint,
        Set<String> idTokenSigningAlgs,
        Set<String> codeChallengeMethods) {

    public OidcProviderMetadata {
        Objects.requireNonNull(issuer, "issuer");
        Objects.requireNonNull(authorizationEndpoint, "authorizationEndpoint");
        Objects.requireNonNull(tokenEndpoint, "tokenEndpoint");
        Objects.requireNonNull(jwksUri, "jwksUri");
        idTokenSigningAlgs = idTokenSigningAlgs == null ? Set.of() : Set.copyOf(idTokenSigningAlgs);
        codeChallengeMethods = codeChallengeMethods == null ? Set.of() : Set.copyOf(codeChallengeMethods);
    }
}
