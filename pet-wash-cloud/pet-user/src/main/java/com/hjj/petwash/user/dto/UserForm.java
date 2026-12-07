package com.hjj.petwash.user.dto;

import lombok.Data;

/**
 * 用户新增 / 修改的入参。
 *
 * 为什么不直接用 User 实体接参：
 *   实体的 id、createTime 这类字段不该由客户端控制（批量赋值风险），
 *   而且实体里有 openid 等不对外开放的字段。
 *   单独一个 Form 只暴露允许修改的字段，边界清晰。
 */
@Data
public class UserForm {

    /** 登录账号，仅新增时必填，不允许修改 */
    private String username;

    /** 密码，新增必填；修改时为空表示不改 */
    private String password;

    private String name;

    private String phone;

    /** 性别 0 女 1 男 */
    private String sex;

    private String idNumber;

    private String avatar;
}
