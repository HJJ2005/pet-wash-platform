package com.hjj.petwash.order.entity;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 收货地址。
 *
 * 数据库里的 default_flag 是生成列（仅用于唯一约束），不映射到实体 ——
 * 业务代码永远不该读写它。
 */
@Data
public class AddressBook {

    private Long id;

    private Long userId;

    private String consignee;

    private String phone;

    private String province;

    private String city;

    private String district;

    private String detail;

    /** 1 家 2 公司 3 学校 */
    private Integer label;

    /** 1 是 0 否 */
    private Integer isDefault;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /** 供前端直接展示的完整地址，不落库 */
    public String getFullAddress() {
        StringBuilder sb = new StringBuilder();
        if (province != null) {
            sb.append(province);
        }
        if (city != null) {
            sb.append(city);
        }
        if (district != null) {
            sb.append(district);
        }
        if (detail != null) {
            sb.append(detail);
        }
        return sb.toString();
    }
}
