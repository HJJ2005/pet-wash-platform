package com.hjj.petwash.user.entity;

import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * C 端用户实体，字段对齐单体 pet_wash.user。
 *
 * 从单体 pet-pojo 的 User 搬来，字段保持一致（order 通过 Feign 调 getById 时
 * 只取 id/username/name/phone/avatar 五个字段，其余字段为将来扩展预留）。
 */
@Data
public class User implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;

    /** 登录账号 */
    private String username;

    private String role;

    /** 密码：BCrypt 或 MD5（老数据），登录时兼容两者并自动升级 */
    private String password;

    /** 微信用户唯一标识 */
    private String openid;

    /** 姓名 */
    private String name;

    /** 手机号 */
    private String phone;

    /** 性别 0 女 1 男 */
    private String sex;

    /** 身份证号 */
    private String idNumber;

    /** 头像 */
    private String avatar;

    /** 注册时间 */
    private LocalDateTime createTime;
}
