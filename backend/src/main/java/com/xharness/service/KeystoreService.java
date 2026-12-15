package com.xharness.service;

import com.xharness.common.BizException;
import com.xharness.config.HarnessProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Base64;
import java.util.Set;

/**
 * 密钥库：GitLab token / DB 密码等明文只落在本机文件，DB 只存引用名。
 * MVP 用 Base64 + 文件 600 权限，生产可替换为 Vault。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KeystoreService {

    private final HarnessProperties props;

    private Path keyPath(String ref) {
        if (ref == null || ref.isBlank() || ref.contains("..") || ref.contains("/") || ref.contains("\\")) {
            throw new BizException("非法的密钥引用名");
        }
        Path dir = Paths.get(props.getKeystoreDir());
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new BizException("无法创建密钥库目录: " + e.getMessage());
        }
        return dir.resolve(ref + ".key");
    }

    /** 写入密钥明文 */
    public void put(String ref, String secret) {
        try {
            Path p = keyPath(ref);
            String encoded = Base64.getEncoder().encodeToString(secret.getBytes(StandardCharsets.UTF_8));
            Files.writeString(p, encoded, StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(p, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            } catch (UnsupportedOperationException ignored) {
                // Windows 文件系统不支持 POSIX 权限，忽略
            }
            log.info("密钥已写入: {}", ref);
        } catch (IOException e) {
            throw new BizException("写入密钥失败: " + e.getMessage());
        }
    }

    /** 读取密钥明文，不存在返回 null */
    public String get(String ref) {
        if (ref == null || ref.isBlank()) {
            return null;
        }
        try {
            Path p = keyPath(ref);
            if (!Files.exists(p)) {
                return null;
            }
            String encoded = Files.readString(p, StandardCharsets.UTF_8).trim();
            return new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new BizException("读取密钥失败: " + e.getMessage());
        }
    }

    public void delete(String ref) {
        try {
            Files.deleteIfExists(keyPath(ref));
        } catch (IOException e) {
            throw new BizException("删除密钥失败: " + e.getMessage());
        }
    }
}
