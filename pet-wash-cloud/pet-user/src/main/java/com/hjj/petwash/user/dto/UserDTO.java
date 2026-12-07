package com.hjj.petwash.user.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户信息传输对象。
 *
 * 注意：**绝不能包含 password**。任何把实体直接返回给前端的写法，
 * 都会把 BCrypt 哈希泄露出去。
 */
@Data
public class UserDTO {

    private Long id;

    private String username;

    /** 姓名，对应单体 User 实体的 name 字段 */
    private String name;

    private String phone;

    /** 头像 */
    private String avatar;

    /** 性别 */
    private String sex;

    /** 注册时间（个人中心展示用） */
    private LocalDateTime createTime;
}
