package com.hjj.petwash.order.dto;

import lombok.Data;

/**
 * 用户信息传输对象（order 侧）。
 *
 * 用于接收 pet-user 服务返回的 JSON。
 * Feign 按【字段名】做 JSON 映射，因此这里的字段必须与
 * pet-user 模块中的 UserDTO 完全一致，否则对应字段会解析为 null。
 *
 * 注意：规范做法是把这类跨服务共享的 DTO 抽到公共模块（如 pet-common）中，
 * 两边依赖同一份定义；当前为了保持工程独立，先在各自模块内各留一份。
 */
@Data
public class UserDTO {

    private Long id;

    private String username;

    /** 姓名，对应 pet-user 侧 UserDTO 的 name */
    private String name;

    private String phone;

    /** 头像 */
    private String avatar;
}
