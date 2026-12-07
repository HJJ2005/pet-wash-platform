package com.hjj.petwash.seckill.mapper;

import com.hjj.petwash.seckill.entity.UserCoupon;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 用户券 Mapper。
 *
 * 这个表承载「一人一单」的最后一道防线：
 *   Redis Set 先挡掉 99% 的重复请求，但极端并发下（同一用户两个请求同时
 *   通过 Lua 的机会理论上不存在，因为 Lua 是原子的），仍有兜底需要 ——
 *   唯一索引 uk_user_coupon 会让第二笔 INSERT 直接失败。
 */
@Mapper
public interface UserCouponMapper {

    @Insert("INSERT INTO user_coupon(user_id, coupon_id, coupon_no, status, pay_status) " +
            "VALUES(#{userId}, #{couponId}, #{couponNo}, 1, #{payStatus})")
    int insert(UserCoupon userCoupon);

    /** 查询某个用户拥有的券（券列表接口用） */
    @Select("SELECT id, user_id AS userId, coupon_id AS couponId, coupon_no AS couponNo, " +
            "status, create_time AS createTime " +
            "FROM user_coupon WHERE user_id = #{userId} ORDER BY id DESC")
    List<UserCoupon> selectByUserId(@Param("userId") Long userId);

    /**
     * 我的券（含券配置）—— 个人中心展示用。
     *
     * 状态直接在这里算好：
     *   USED      已核销
     *   EXPIRED   未使用但已过期
     *   AVAILABLE 可用
     *
     * 为什么不让前端自己比时间：客户端时钟可能不准，时区也可能不同，
     * 「这张券还能不能用」不该由浏览器判断。
     */
    @Select("SELECT uc.id AS userCouponId, uc.coupon_id AS couponId, uc.coupon_no AS couponNo, " +
            "       uc.status, uc.create_time AS createTime, uc.use_time AS useTime, " +
            "       uc.order_no AS orderNo, " +
            "       c.title, c.discount_amount AS discountAmount, c.threshold, c.price, " +
            "       uc.pay_status AS payStatus, uc.pay_time AS payTime, " +
            "       DATE_FORMAT(c.end_time, '%Y-%m-%d') AS endDate, " +
            "       CASE WHEN uc.status = 2 THEN 'USED' " +
            "            WHEN c.id IS NULL THEN 'EXPIRED' " +
            "            WHEN c.end_time < NOW() THEN 'EXPIRED' " +
            "            WHEN uc.pay_status = 0 THEN 'PENDING' " +
            "            ELSE 'AVAILABLE' END AS state " +
            "FROM user_coupon uc LEFT JOIN coupon c ON c.id = uc.coupon_id " +
            "WHERE uc.user_id = #{userId} ORDER BY uc.id DESC")
    List<Map<String, Object>> selectDetailByUserId(@Param("userId") Long userId);

    /** 判断某个用户是否已经抢到过这张券 */
    @Select("SELECT COUNT(*) FROM user_coupon WHERE user_id = #{userId} AND coupon_id = #{couponId}")
    int countByUserAndCoupon(@Param("userId") Long userId, @Param("couponId") Long couponId);

    /**
     * 清空某张券的所有发放记录（仅本地压测重置用）。
     *
     * 生产环境绝不能有这个方法：券一旦发出去就是用户的资产，
     * 删除等于凭空没收。这里只服务于「反复跑压测」的学习场景。
     */
    @Delete("DELETE FROM user_coupon WHERE coupon_id = #{couponId}")
    int deleteByCoupon(@Param("couponId") Long couponId);

    // ------------------------------------------------------------------
    // 下单抵扣（order 服务通过 Feign 调用）
    // ------------------------------------------------------------------

    /**
     * 该用户在当前订单金额下可用的券。
     *
     * JOIN coupon 是为了直接带出门槛/减免/有效期，
     * 否则每张券还要再查一次配置表（N+1）。
     * 排序：先按减免金额降序（优先推荐最划算的），同额按到期时间升序（先到期的先用）。
     */
    @Select("SELECT uc.id AS userCouponId, uc.coupon_id AS couponId, uc.coupon_no AS couponNo, " +
            "       c.title, c.discount_amount AS discountAmount, c.threshold, " +
            "       DATE_FORMAT(c.end_time, '%Y-%m-%d') AS endDate " +
            "FROM user_coupon uc JOIN coupon c ON c.id = uc.coupon_id " +
            "WHERE uc.user_id = #{userId} AND uc.status = 1 AND uc.pay_status = 1 " +
            "  AND c.status = 1 AND c.end_time >= NOW() " +
            "  AND c.threshold <= #{amount} " +
            "ORDER BY c.discount_amount DESC, c.end_time ASC")
    List<Map<String, Object>> selectAvailable(@Param("userId") Long userId,
                                              @Param("amount") BigDecimal amount);

    /**
     * 核销。
     *
     * 关键是 WHERE 里的 `status = 1`：两个请求同时拿同一张券下单，
     * 数据库只会让其中一个更新成功，另一个影响行数 = 0。
     * 这比「先查再改」可靠，不需要额外加锁。
     */
    @Update("UPDATE user_coupon SET status = 2, use_time = NOW(), order_no = #{orderNo} " +
            "WHERE id = #{id} AND status = 1")
    int markUsed(@Param("id") Long id, @Param("orderNo") String orderNo);

    /**
     * 回滚核销（下单后续步骤失败时补偿）。
     *
     * 带 order_no 条件：只能撤销「这一单」造成的核销，
     * 不会误把别人已经付过款的券恢复成未使用。
     */
    @Update("UPDATE user_coupon SET status = 1, use_time = NULL, order_no = NULL " +
            "WHERE id = #{id} AND status = 2 AND order_no = #{orderNo}")
    int release(@Param("id") Long id, @Param("orderNo") String orderNo);

    /** 核销前取券配置，用于校验归属、门槛和计算抵扣 */
    @Select("SELECT uc.id AS userCouponId, uc.user_id AS userId, uc.coupon_id AS couponId, " +
            "       uc.status, uc.pay_status AS payStatus, uc.order_no AS orderNo, " +
            "       c.title, c.discount_amount AS discountAmount, c.threshold, " +
            "       c.status AS couponStatus, c.end_time AS endTime " +
            "FROM user_coupon uc JOIN coupon c ON c.id = uc.coupon_id WHERE uc.id = #{id}")
    Map<String, Object> selectDetailById(@Param("id") Long id);

    // ------------------------------------------------------------------
    // 购券支付
    // ------------------------------------------------------------------

    /**
     * 按券码查。
     *
     * 为什么支付用券码而不是 id：抢券是异步落库的，接口返回时
     * user_coupon 的行可能还不存在，只能先拿 couponNo，付款时再换 id。
     */
    @Select("SELECT uc.id, uc.user_id AS userId, uc.coupon_id AS couponId, " +
            "       uc.coupon_no AS couponNo, uc.status, uc.pay_status AS payStatus, " +
            "       uc.pay_time AS payTime, uc.create_time AS createTime, " +
            "       c.title, c.price " +
            "FROM user_coupon uc LEFT JOIN coupon c ON c.id = uc.coupon_id " +
            "WHERE uc.coupon_no = #{couponNo}")
    Map<String, Object> selectByCouponNo(@Param("couponNo") String couponNo);

    /**
     * 标记已支付。
     *
     * WHERE pay_status = 0 让重复支付影响 0 行 —— 天然幂等，
     * 用户连点两次也不会重复扣款（这里的"扣款"是模拟的，但幂等逻辑是真的）。
     */
    @Update("UPDATE user_coupon SET pay_status = 1, pay_time = NOW() " +
            "WHERE id = #{id} AND pay_status = 0")
    int markPaid(@Param("id") Long id);
}
