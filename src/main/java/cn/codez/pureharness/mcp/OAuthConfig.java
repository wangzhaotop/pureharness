package cn.codez.pureharness.mcp;

import java.util.List;

/**
 * MCP HTTP server 的 OAuth 配置。
 * <p>
 * 支持三种拿 token 的方式，按优先级：
 * <ol>
 *   <li>配置里直接给 {@code accessToken}</li>
 *   <li>有 {@code refreshToken} 就刷新</li>
 *   <li>{@code grant=client_credentials} 或 {@code grant=authorization_code}</li>
 * </ol>
 * {@code authorization_code} 走 PKCE + 本地回调，浏览器授权一次后 token 会缓存到
 * {@code ~/.pureharness/mcp-oauth.json}，下次直接复用。
 *
 * @param grant            client_credentials / authorization_code
 * @param authorizationUrl 授权端点（authorization_code 必填）
 * @param tokenUrl         token 端点（必填）
 * @param clientId         客户端 id
 * @param clientSecret     客户端密钥，可空（公共客户端）
 * @param scopes           权限范围
 * @param redirectUri      回调地址；留空则用 http://127.0.0.1:&lt;随机端口&gt;/callback
 * @param audience         部分服务端要求的 audience
 * @param tokenAuth        basic / post，凭据放 Basic 头还是表单，默认 basic
 * @param accessToken      预先拿到的 token，可空
 * @param refreshToken     刷新 token，可空
 * @param cacheTokens      是否把 token 落盘，默认 true
 * @param resource         RFC 8707 resource indicator，默认用 MCP server 的 url
 * @author Wangzzz
 * @version 1.0
 * @since 2026-12-12
 */
public record OAuthConfig(
        String grant,
        String authorizationUrl,
        String tokenUrl,
        String clientId,
        String clientSecret,
        List<String> scopes,
        String redirectUri,
        String audience,
        String tokenAuth,
        String accessToken,
        String refreshToken,
        boolean cacheTokens,
        String resource
) {

    public boolean authorizationCode() {
        return "authorization_code".equalsIgnoreCase(grant);
    }

    public boolean clientCredentials() {
        return !authorizationCode();
    }
}
