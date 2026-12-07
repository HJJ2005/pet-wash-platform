package com.hjj.petwash.user.utils;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;

/**
 * JWT 工具类 —— 从单体 pet-common 的 com.hjj.petwash.utils.JwtUtil 复制而来，
 * 实现完全一致，保证两边签发的 token 能互相校验。
 */
public class JwtUtil {

    /**
     * 生成 jwt
     * 使用 HS256 算法，密钥为调用方传入的字符串
     *
     * @param secretKey jwt 密钥
     * @param ttlMillis 过期时间（毫秒）
     * @param claims    要携带的信息
     */
    public static String createJWT(String secretKey, long ttlMillis, Map<String, Object> claims) {
        SignatureAlgorithm signatureAlgorithm = SignatureAlgorithm.HS256;

        long expMillis = System.currentTimeMillis() + ttlMillis;
        Date exp = new Date(expMillis);

        JwtBuilder builder = Jwts.builder()
                .setClaims(claims)
                .signWith(signatureAlgorithm, secretKey.getBytes(StandardCharsets.UTF_8))
                .setExpiration(exp);

        return builder.compact();
    }

    /**
     * 解析 jwt
     *
     * @param secretKey jwt 密钥
     * @param token     加密后的 token
     */
    public static Claims parseJWT(String secretKey, String token) {
        return Jwts.parser()
                .setSigningKey(secretKey.getBytes(StandardCharsets.UTF_8))
                .parseClaimsJws(token)
                .getBody();
    }
}
