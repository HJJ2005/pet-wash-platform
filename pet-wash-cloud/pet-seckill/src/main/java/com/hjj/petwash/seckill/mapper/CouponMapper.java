package com.hjj.petwash.seckill.mapper;

import com.hjj.petwash.seckill.entity.Coupon;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 优惠券定义 Mapper。
 *
 * 抢购链路上只在两处用到：预热（把券信息加载进 Redis）、查询券详情。
 * 另外管理后台需要增删改查，所以补齐了写方法 ——
 * 写操作只影响「活动配置」，不会动已经发出去的券（user_coupon）。
 */
@Mapper
public interface CouponMapper {

    @Select("SELECT id, title, discount_amount AS discountAmount, threshold, price, " +
            "total_stock AS totalStock, " +
            "start_time AS startTime, end_time AS endTime, status " +
            "FROM coupon WHERE id = #{id}")
    Coupon selectById(@Param("id") Long id);

    /** 预热时用来算「已经卖出去多少」，避免活动重启时把库存重置成满额 */
    @Select("SELECT COUNT(*) FROM user_coupon WHERE coupon_id = #{couponId}")
    int countSold(@Param("couponId") Long couponId);

    /**
     * C 端：当前真的可以领的券 —— 上架 + 在有效期内。
     *
     * 管理端可能配了「未来开始」或「已结束」的券，那些不该出现在用户端，
     * 所以时间窗判断放在 SQL 里，而不是拉到前端过滤。
     */
    @Select("SELECT id, title, discount_amount AS discountAmount, threshold, price, " +
            "       total_stock AS totalStock, start_time AS startTime, " +
            "       end_time AS endTime, status " +
            "FROM coupon " +
            "WHERE status = 1 AND start_time <= #{now} AND end_time >= #{now} " +
            "ORDER BY id DESC")
    List<Coupon> selectActive(@Param("now") LocalDateTime now);
    /**
     * C 端秒杀列表：**所有上架券**，含未开始 / 进行中 / 已结束。
     *
     * 和 selectActive 的区别：那个只给「现在能领」的，用户看不到活动全貌；
     * 秒杀页需要「未开始显示倒计时、进行中显示剩余时间、已结束置灰」，
     * 否则用户根本感觉不到这是限时活动。
     *
     * 相对秒数交给 MySQL 的 TIMESTAMPDIFF 算，不用前端本地时钟 ——
     * 客户端时间不准时，倒计时会一直是错的。
     */
    @Select("SELECT id, title, discount_amount AS discountAmount, threshold, price, " +
            "       total_stock AS totalStock, " +
            "       DATE_FORMAT(start_time, '%Y-%m-%d %H:%i') AS startTimeText, " +
            "       DATE_FORMAT(end_time, '%Y-%m-%d %H:%i') AS endTimeText, " +
            "       TIMESTAMPDIFF(SECOND, NOW(), start_time) AS startsIn, " +
            "       TIMESTAMPDIFF(SECOND, NOW(), end_time) AS endsIn, " +
            "       CASE WHEN start_time > NOW() THEN 'UPCOMING' " +
            "            WHEN end_time < NOW() THEN 'ENDED' " +
            "            ELSE 'ONGOING' END AS phase " +
            "FROM coupon WHERE status = 1 " +
            "ORDER BY CASE WHEN start_time > NOW() THEN 0 " +
            "              WHEN end_time >= NOW() THEN 1 ELSE 2 END, " +
            "         start_time ASC, id DESC")
    List<Map<String, Object>> selectOnShelf();

    // ------------------------------------------------------------------
    // 管理端
    // ------------------------------------------------------------------

    @Select("<script>" +
            "SELECT id, title, discount_amount AS discountAmount, threshold, price, " +
            "       total_stock AS totalStock, start_time AS startTime, " +
            "       end_time AS endTime, status " +
            "FROM coupon " +
            "<where>" +
            "  <if test='keyword != null and keyword != \"\"'>" +
            "    AND title LIKE CONCAT('%', #{keyword}, '%')" +
            "  </if>" +
            "</where>" +
            " ORDER BY id DESC LIMIT #{size} OFFSET #{offset}" +
            "</script>")
    List<Coupon> selectPage(@Param("keyword") String keyword,
                            @Param("offset") int offset,
                            @Param("size") int size);

    @Select("<script>" +
            "SELECT COUNT(*) FROM coupon " +
            "<where>" +
            "  <if test='keyword != null and keyword != \"\"'>" +
            "    AND title LIKE CONCAT('%', #{keyword}, '%')" +
            "  </if>" +
            "</where>" +
            "</script>")
    long countByKeyword(@Param("keyword") String keyword);

    @Insert("INSERT INTO coupon(title, discount_amount, threshold, price, total_stock, " +
            "start_time, end_time, status) " +
            "VALUES(#{title}, #{discountAmount}, #{threshold}, #{price}, #{totalStock}, " +
            "#{startTime}, #{endTime}, #{status})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Coupon coupon);

    @Update("<script>" +
            "UPDATE coupon " +
            "<set>" +
            "  <if test='title != null'>title = #{title},</if>" +
            "  <if test='discountAmount != null'>discount_amount = #{discountAmount},</if>" +
            "  <if test='threshold != null'>threshold = #{threshold},</if>" +
            "  <if test='price != null'>price = #{price},</if>" +
            "  <if test='totalStock != null'>total_stock = #{totalStock},</if>" +
            "  <if test='startTime != null'>start_time = #{startTime},</if>" +
            "  <if test='endTime != null'>end_time = #{endTime},</if>" +
            "  <if test='status != null'>status = #{status},</if>" +
            "</set>" +
            " WHERE id = #{id}" +
            "</script>")
    int update(Coupon coupon);

    @Delete("DELETE FROM coupon WHERE id = #{id}")
    int deleteById(@Param("id") Long id);
}
