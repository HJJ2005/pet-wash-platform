package com.hjj.petwash.order.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单实体（只保留 下单真正用到的字段）。
 *
 * 完整表结构见 pet_order.orders（从单体 pet_wash.orders 复制而来），
 * 其余字段都有数据库默认值，这里不重复映射。
 */
public class OrderEntity {

    private Long id;
    private String number;
    private Long userId;

    /** 实付金额 = originalAmount - discountAmount */
    private BigDecimal amount;

    /** 优惠前原价（没用券时等于 amount） */
    private BigDecimal originalAmount;

    /** 优惠券抵扣金额，没用券时为 0 */
    private BigDecimal discountAmount;

    /** 使用的券配置 id（coupon 表） */
    private Long couponId;

    /** 使用的用户券 id（user_coupon 表），核销与回滚都靠它 */
    private Long userCouponId;

    /** 服务方式：1=上门服务 2=到店服务 */
    private Integer serviceType;

    /** 用户期望的服务时间 */
    private LocalDateTime appointmentTime;

    /** 联系人（上门服务必填） */
    private String contactName;

    /** 联系电话 */
    private String contactPhone;

    /** 上门地址（到店服务为 null） */
    private String address;

    /** 用户备注 */
    private String remark;

    private LocalDateTime orderTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getNumber() {
        return number;
    }

    public void setNumber(String number) {
        this.number = number;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public LocalDateTime getOrderTime() {
        return orderTime;
    }

    public void setOrderTime(LocalDateTime orderTime) {
        this.orderTime = orderTime;
    }

    public BigDecimal getOriginalAmount() {
        return originalAmount;
    }

    public void setOriginalAmount(BigDecimal originalAmount) {
        this.originalAmount = originalAmount;
    }

    public BigDecimal getDiscountAmount() {
        return discountAmount;
    }

    public void setDiscountAmount(BigDecimal discountAmount) {
        this.discountAmount = discountAmount;
    }

    public Long getCouponId() {
        return couponId;
    }

    public void setCouponId(Long couponId) {
        this.couponId = couponId;
    }

    public Long getUserCouponId() {
        return userCouponId;
    }

    public void setUserCouponId(Long userCouponId) {
        this.userCouponId = userCouponId;
    }
    public Integer getServiceType() {
        return serviceType;
    }

    public void setServiceType(Integer serviceType) {
        this.serviceType = serviceType;
    }

    public LocalDateTime getAppointmentTime() {
        return appointmentTime;
    }

    public void setAppointmentTime(LocalDateTime appointmentTime) {
        this.appointmentTime = appointmentTime;
    }

    public String getContactName() {
        return contactName;
    }

    public void setContactName(String contactName) {
        this.contactName = contactName;
    }

    public String getContactPhone() {
        return contactPhone;
    }

    public void setContactPhone(String contactPhone) {
        this.contactPhone = contactPhone;
    }

    public String getAddress() {
        return address;
    }

    public void setAddress(String address) {
        this.address = address;
    }

    public String getRemark() {
        return remark;
    }

    public void setRemark(String remark) {
        this.remark = remark;
    }
}
