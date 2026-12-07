package com.hjj.petwash.order.mapper;

import com.hjj.petwash.order.entity.OrderEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 订单表 Mapper（写 pet_order 库）。
 *
 * 注意：这里用的是普通 INSERT，没有额外分支——Seata AT 会在执行 SQL 时
 * 自动解析并生成 undo_log，不需要业务代码配合。
 */
@Mapper
public interface OrderMapper {

    @Insert("INSERT INTO orders(number, status, user_id, address_book_id, order_time, " +
            "pay_method, pay_status, amount, original_amount, discount_amount, coupon_id, user_coupon_id, " +
            "service_type, appointment_time, contact_name, contact_phone, address, remark, " +
            "delivery_status, tableware_status) " +
            "VALUES(#{number}, 1, #{userId}, 1, #{orderTime}, 1, 0, #{amount}, #{originalAmount}, " +
            "#{discountAmount}, #{couponId}, #{userCouponId}, " +
            "#{serviceType}, #{appointmentTime}, #{contactName}, #{contactPhone}, #{address}, #{remark}, 1, 1)")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(OrderEntity order);

    @Select("SELECT slot_number FROM appointment_slot_guard WHERE slot_number = #{slot} FOR UPDATE")
    Integer lockAppointmentSlot(@Param("slot") int slot);

    @Update("UPDATE appointment_slot_guard SET revision = revision + 1 WHERE slot_number = #{slot}")
    int markAppointmentSlotChanged(@Param("slot") int slot);

    @Select("SELECT COUNT(*) FROM orders WHERE appointment_time >= #{start} " +
            "AND appointment_time < #{end} AND status NOT IN (6,7)")
    int countBookedAppointments(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Select("SELECT id FROM orders WHERE number = #{number}")
    Long selectIdByNumber(@Param("number") String number);

    /**
     * 支付：待付款 -> 已付款。
     *
     * WHERE 带 status = 1 是幂等的关键：
     *   用户连点两次支付、或支付回调重复到达时，第二次影响行数 = 0，
     *   不会把「已取消」的订单重新改成「已付款」。
     */
    @Update("UPDATE orders SET status = 2, pay_status = 1, pay_time = NOW() " +
            "WHERE id = #{id} AND status = 1")
    int markPaid(@Param("id") Long id);

    /**
     * 推进订单状态（管理端驱动）。
     *
     * WHERE 里的 `status = #{from}` 是这套状态机的核心：
     * 它把「当前状态是否合法」这个判断交给数据库，而不是先查再改。
     * 两个管理员同时点「发货」，只有一个能把 2 改成 3，另一个影响 0 行。
     *
     * cancel_reason 只在取消时才用，所以用 COALESCE 兜住：
     * 传 null 时保留原值，不会把之前记录的取消原因冲掉。
     */
    @Update("UPDATE orders SET status = #{to}, " +
            "       cancel_reason = COALESCE(#{reason}, cancel_reason) " +
            "WHERE id = #{id} AND status = #{from}")
    int advanceStatus(@Param("id") Long id,
                      @Param("from") int from,
                      @Param("to") int to,
                      @Param("reason") String reason);

    /**
     * 退款。
     *
     * pay_status 置 2（已退款）而不是删订单 —— 钱退过这件事必须留痕，
     * 否则用户投诉「我明明收到退款了」时无从查证。
     *
     * WHERE 带 status IN (2,3)：只允许待发货 / 已发货退款，
     * 派送中和已完成不接受退款（服务已经/正在发生，库存也不该退）。
     */
    @Update("UPDATE orders SET status = 7, pay_status = 2, refund_time = NOW(), " +
            "       refund_reason = #{reason} " +
            "WHERE id = #{id} AND status IN (2, 3)")
    int refund(@Param("id") Long id, @Param("reason") String reason);

    /**
     * 退款时取明细（要 dishId 和数量去还库存）。
     *
     * 为什么不直接用 orders 表：orders 上没有 dish_id 字段，
     * 服务项目信息只在明细里。
     */
    @Select("SELECT dish_id AS dishId, number FROM order_detail WHERE order_id = #{orderId}")
    java.util.List<java.util.Map<String, Object>> selectDetailForRefund(@Param("orderId") Long orderId);

    @Select("SELECT COUNT(*) FROM orders WHERE number = #{number}")
    int countByNumber(@Param("number") String number);

    /**
     * 状态机式更新（关单用）。
     *
     * 关键是 WHERE 里带了 `status = #{fromStatus}`：
     *   - 订单已支付（status=2）时，条件不成立，影响行数 = 0
     *   - 订单已被关过（status=6）时，同样 0
     *
     * 返回 0 就是「状态已经变了，不该再动它」—— 这是关单链路的第一道幂等保护，
     * 比先 SELECT 再 UPDATE 可靠：并发下两个线程都查到「待付款」也没关系，
     * 数据库只会让其中一个改成功。
     */
    @Update("UPDATE orders SET status = #{toStatus}, cancel_reason = #{reason} " +
            "WHERE number = #{number} AND status = #{fromStatus}")
    int updateStatus(@Param("number") String number,
                     @Param("fromStatus") int fromStatus,
                     @Param("toStatus") int toStatus,
                     @Param("reason") String reason);

    @Select("SELECT status FROM orders WHERE number = #{number}")
    Integer selectStatus(@Param("number") String number);

    // ------------------------------------------------------------------
    // 查询（前端订单列表用）
    // ------------------------------------------------------------------

    /**
     * 分页查询订单，可按用户、状态过滤。
     *
     * 返回 Map 而不是实体：orders 表字段多（配送/餐具/取消原因…），
     * 前端只需要其中几列。用 Map 说明「这是视图，不是领域对象」，
     * 也避免为了几个查询字段去扩充实体。
     */
    @Select("<script>" +
            "SELECT id, number, status, user_id AS userId, amount, " +
            "       original_amount AS originalAmount, discount_amount AS discountAmount, " +
            "       coupon_id AS couponId, user_coupon_id AS userCouponId, " +
            "       order_time AS orderTime, pay_status AS payStatus, pay_time AS payTime, " +
            "       cancel_reason AS cancelReason, " +
            "       service_type AS serviceType, appointment_time AS appointmentTime, " +
            "       contact_name AS contactName, contact_phone AS contactPhone, address, remark, " +
            "       refund_time AS refundTime, refund_reason AS refundReason " +
            "FROM orders " +
            "<where>" +
            "  <if test='userId != null'>AND user_id = #{userId}</if>" +
            "  <if test='status != null'>AND status = #{status}</if>" +
            "</where>" +
            " ORDER BY id DESC LIMIT #{size} OFFSET #{offset}" +
            "</script>")
    java.util.List<java.util.Map<String, Object>> selectPage(
            @Param("userId") Long userId,
            @Param("status") Integer status,
            @Param("offset") int offset,
            @Param("size") int size);

    @Select("<script>" +
            "SELECT COUNT(*) FROM orders " +
            "<where>" +
            "  <if test='userId != null'>AND user_id = #{userId}</if>" +
            "  <if test='status != null'>AND status = #{status}</if>" +
            "</where>" +
            "</script>")
    long countPage(@Param("userId") Long userId, @Param("status") Integer status);

    @Select("SELECT id, number, status, user_id AS userId, amount, " +
            "       original_amount AS originalAmount, discount_amount AS discountAmount, " +
            "       coupon_id AS couponId, user_coupon_id AS userCouponId, " +
            "       order_time AS orderTime, pay_status AS payStatus, pay_time AS payTime, " +
            "       cancel_reason AS cancelReason, " +
            "       service_type AS serviceType, appointment_time AS appointmentTime, " +
            "       contact_name AS contactName, contact_phone AS contactPhone, address, remark, " +
            "       refund_time AS refundTime, refund_reason AS refundReason " +
            "FROM orders WHERE id = #{id}")
    java.util.Map<String, Object> selectById(@Param("id") Long id);

    /**
     * 扫描超时未支付的订单（，XXL-JOB 兜底任务用）。
     *
     * 为什么要这条 SQL：延迟消息是关单的**主路径**，但消息可能丢（发送失败、
     * broker 数据被清理）。定时扫描是**兜底路径**，两者互补：
     *   延迟消息 → 精确到秒，只处理到期的那一单
     *   定时扫描 → 粗粒度（每 5 分钟），但漏掉的单子一定能被捞回来
     *
     * 联表带出 dishId 和数量，是为了关单时能直接退库存，不用再查一次库。
     */
    @Select("SELECT id FROM orders WHERE status = 1 AND order_time <= #{cutoff} " +
            "ORDER BY order_time, id LIMIT #{limit}")
    java.util.List<Long> selectTimeoutPending(
            @Param("cutoff") LocalDateTime cutoff, @Param("limit") int limit);

    /** 每日营业统计：已支付及以后的订单数量（报表任务用） */
    @Select("SELECT COUNT(*) FROM orders WHERE pay_time >= #{start} AND pay_time < #{end}")
    int countPaidOrders(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Select("SELECT COALESCE(SUM(amount), 0) FROM orders WHERE pay_time >= #{start} AND pay_time < #{end}")
    java.math.BigDecimal sumPaidAmount(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Select("SELECT COALESCE(SUM(amount), 0) FROM orders WHERE refund_time >= #{start} AND refund_time < #{end}")
    java.math.BigDecimal sumRefundedAmount(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    // ------------------------------------------------------------------
    // 管理端图表用的聚合查询
    //
    // 原则：聚合放在数据库做。四万条订单拉到 Java 里 group by 也能算，
    // 但那是把「数据库擅长的事」搬到应用层，数据量一大就拖垮接口。
    // ------------------------------------------------------------------

    /** 各状态订单数，用来画状态分布环形图 */
    @Select("SELECT status, COUNT(*) AS cnt FROM orders GROUP BY status")
    java.util.List<java.util.Map<String, Object>> countGroupByStatus();

    @Select("SELECT DATE_FORMAT(event_time, '%Y-%m-%d') AS day, SUM(order_count) AS orders, " +
            "SUM(revenue) AS revenue FROM (" +
            "SELECT order_time AS event_time, 1 AS order_count, 0 AS revenue FROM orders WHERE order_time >= #{start} " +
            "UNION ALL SELECT pay_time, 0, amount FROM orders WHERE pay_time >= #{start} " +
            "UNION ALL SELECT refund_time, 0, -amount FROM orders WHERE refund_time >= #{start}" +
            ") events GROUP BY DATE_FORMAT(event_time, '%Y-%m-%d') ORDER BY day")
    java.util.List<java.util.Map<String, Object>> dailyStats(@Param("start") LocalDateTime start);

    /** 累计实收减去累计退款 */
    @Select("SELECT COALESCE(SUM(CASE WHEN pay_time IS NOT NULL AND refund_time IS NULL THEN amount ELSE 0 END), 0) FROM orders")
    java.math.BigDecimal sumRevenue();

    @Select("SELECT COUNT(*) FROM orders WHERE pay_time IS NOT NULL")
    long countPaid();

    /**
     * 查询指定日期的预约日历。
     * 预约是宠物门店的核心履约对象，不再只把 appointment_time 当成订单附属字段。
     */
    @Select("<script>" +
            "SELECT o.id, o.number, o.status, o.user_id AS userId, " +
            "       o.service_type AS serviceType, o.appointment_time AS appointmentTime, " +
            "       o.contact_name AS contactName, o.contact_phone AS contactPhone, " +
            "       o.address, o.remark, o.amount, " +
            "       d.name AS serviceName, d.number AS quantity " +
            "FROM orders o LEFT JOIN order_detail d ON d.order_id = o.id " +
            "WHERE o.appointment_time &gt;= #{start} " +
            "  AND o.appointment_time &lt; #{end} " +
            "  AND o.status NOT IN (6, 7) " +
            "ORDER BY o.appointment_time ASC, o.id ASC" +
            "</script>")
    java.util.List<java.util.Map<String, Object>> selectAppointmentCalendar(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end);
}
