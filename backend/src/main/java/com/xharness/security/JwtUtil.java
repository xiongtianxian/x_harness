package com.xharness.security;

import com.xharness.config.JwtProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

@Component
@RequiredArgsConstructor
public class JwtUtil {

    private final JwtProperties props;

    private SecretKey key() {
        return Keys.hmacShaKeyFor(props.getSecret().getBytes(StandardCharsets.UTF_8));
    }

    public String generate(Long personId, String username, String kind) {
        return generate(personId, username, kind, null);
    }

    /**
     * 生成带作用域的令牌。
     * <p>scope=agent 表示这是注入给智能体进程的受限令牌，只能调用记忆提案等白名单接口，
     * 不能代表用户执行项目/人员/任务等管理操作。
     */
    public String generate(Long personId, String username, String kind, String scope) {
        Date now = new Date();
        io.jsonwebtoken.JwtBuilder builder = Jwts.builder()
                .subject(String.valueOf(personId))
                .claim("username", username)
                .claim("kind", kind)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + props.getExpirationMs()))
                .signWith(key());
        if (scope != null && !scope.isBlank()) builder.claim("scope", scope);
        return builder.compact();
    }

    public Claims parse(String token) {
        return Jwts.parser().verifyWith(key()).build().parseSignedClaims(token).getPayload();
    }

    public Long personId(String token) {
        return Long.valueOf(parse(token).getSubject());
    }
}
