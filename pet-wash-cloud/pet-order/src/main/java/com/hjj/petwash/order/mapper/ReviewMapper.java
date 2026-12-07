package com.hjj.petwash.order.mapper;

import com.hjj.petwash.order.entity.Review;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 商品评价 Mapper。
 *
 * 表在 pet_order 库，和订单同库 —— 提交评价要校验「这笔订单是不是你的、
 * 是不是已完成」，同库就能用本地查询，不用多打一次 Feign。
 */
@Mapper
public interface ReviewMapper {

    String COLUMNS = "id, dish_id AS dishId, user_id AS userId, order_id AS orderId, " +
            "order_number AS orderNumber, user_name AS userName, rating, content, " +
            "anonymous, create_time AS createTime";

    /**
     * 插入评价。
     *
     * 靠 uk_order_dish 唯一索引挡重复，不做「先查后插」——
     * 并发下两个请求都查不到已评价，就会插两条。
     */
    @Insert("INSERT INTO review(dish_id, user_id, order_id, order_number, user_name, " +
            "rating, content, anonymous) VALUES(#{dishId}, #{userId}, #{orderId}, " +
            "#{orderNumber}, #{userName}, #{rating}, #{content}, #{anonymous})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Review review);

    @Select("SELECT " + COLUMNS + " FROM review WHERE dish_id = #{dishId} " +
            "ORDER BY create_time DESC LIMIT #{offset}, #{size}")
    List<Review> selectByDish(@Param("dishId") Long dishId,
                              @Param("offset") int offset,
                              @Param("size") int size);

    @Select("SELECT COUNT(*) FROM review WHERE dish_id = #{dishId}")
    int countByDish(@Param("dishId") Long dishId);

    /** 评分统计：总数、平均分、各星级数量（详情页星级分布条用） */
    @Select("SELECT COUNT(*) AS total, " +
            "       COALESCE(ROUND(AVG(rating), 1), 0) AS avgRating, " +
            "       COALESCE(SUM(rating = 5), 0) AS r5, " +
            "       COALESCE(SUM(rating = 4), 0) AS r4, " +
            "       COALESCE(SUM(rating = 3), 0) AS r3, " +
            "       COALESCE(SUM(rating = 2), 0) AS r2, " +
            "       COALESCE(SUM(rating = 1), 0) AS r1 " +
            "FROM review WHERE dish_id = #{dishId}")
    Map<String, Object> summary(@Param("dishId") Long dishId);

    @Select("SELECT " + COLUMNS + " FROM review WHERE order_id = #{orderId}")
    List<Review> selectByOrder(@Param("orderId") Long orderId);
}
