package com.hjj.petwash.user.utils;

import org.springframework.security.crypto.bcrypt.BCrypt;
import org.springframework.util.DigestUtils;

/**
 * 密码校验工具：兼容 BCrypt（新）与 MD5（单体老数据）两种格式。
 *
 * 为什么有这一层：
 *   单体 pet-take-out 里用户密码是 DigestUtils.md5DigestAsHex（无盐 MD5），
 *   微服务化后新密码统一用 BCrypt（带盐、抗彩虹表）。
 *   但老数据不能强制用户重置密码，所以登录时两种都认：
 *     - 密码以 $2a$/$2b$/$2y$ 开头 → 走 BCrypt 校验
 *     - 否则 → 按 MD5 校验
 *   一旦 MD5 校验通过，就调用方负责把库里的密码升级成 BCrypt（平滑迁移）。
 */
public final class PasswordUtils {

    private PasswordUtils() {
    }

    /**
     * 校验明文密码是否与库里的哈希匹配。
     *
     * @param rawPassword  用户输入的明文
     * @param storedHash   库里存的哈希（BCrypt 或 MD5）
     * @return true 匹配
     */
    public static boolean matches(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null) {
            return false;
        }
        // BCrypt 哈希特征前缀
        if (storedHash.startsWith("$2a$") || storedHash.startsWith("$2b$")
                || storedHash.startsWith("$2y$")) {
            return BCrypt.checkpw(rawPassword, storedHash);
        }
        // 其余按 MD5（单体 DigestUtils.md5DigestAsHex 即无盐 MD5）
        String md5 = DigestUtils.md5DigestAsHex(rawPassword.getBytes());
        // 兼容大小写
        return md5.equalsIgnoreCase(storedHash);
    }

    /**
     * 判断库里存的哈希是不是 BCrypt。
     * 用于决定「登录成功后是否需要把 MD5 升级成 BCrypt」。
     */
    public static boolean isBcrypt(String storedHash) {
        return storedHash != null
                && (storedHash.startsWith("$2a$") || storedHash.startsWith("$2b$")
                    || storedHash.startsWith("$2y$"));
    }

    /**
     * 生成 BCrypt 哈希（登录成功后升级 MD5 老密码用）。
     */
    public static String encode(String rawPassword) {
        return BCrypt.hashpw(rawPassword, BCrypt.gensalt(10));
    }
}
