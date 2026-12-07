package com.hjj.petwash.order.mapper;

import com.hjj.petwash.order.entity.Cart;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 购物车 Mapper。
 *
 * 【核心】addOrIncrement 用 INSERT ... ON DUPLICATE KEY UPDATE，
 * 一条 SQL 完成「没有就插入、有就累加」。
 *
 * 为什么不能「先查后插」：
 *   两个请求同时加同一个商品，都 select 到「没有」，
 *   然后都 insert —— 有唯一索引的话第二条报 Duplicate，
 *   没唯一索引的话插出两行重复商品，购物车出现两个同样的东西。
 *   ON DUPLICATE KEY 依赖 uk_user_dish 唯一索引，由数据库保证原子性。
 */
@Mapper
public interface CartMapper {

    String COLUMNS = "id, user_id AS userId, dish_id AS dishId, quantity, checked, " +
            "create_time AS createTime, update_time AS updateTime";

    @Select("SELECT " + COLUMNS + " FROM cart WHERE user_id = #{userId} " +
            "ORDER BY update_time DESC")
    List<Cart> selectByUser(@Param("userId") Long userId);

    @Select("SELECT " + COLUMNS + " FROM cart WHERE id = #{id} AND user_id = #{userId}")
    Cart selectByIdAndUser(@Param("id") Long id, @Param("userId") Long userId);

    @Select("SELECT " + COLUMNS + " FROM cart WHERE user_id = #{userId} AND dish_id = #{dishId}")
    Cart selectByUserAndDish(@Param("userId") Long userId, @Param("dishId") Long dishId);

    @Select("SELECT COUNT(*) FROM cart WHERE user_id = #{userId}")
    int countByUser(@Param("userId") Long userId);

    /** 加购：有则累加，无则插入。依赖 uk_user_dish */
    @Insert("INSERT INTO cart(user_id, dish_id, quantity, checked) " +
            "VALUES(#{userId}, #{dishId}, #{quantity}, 1) " +
            "ON DUPLICATE KEY UPDATE quantity = quantity + #{quantity}, checked = 1")
    int addOrIncrement(@Param("userId") Long userId,
                       @Param("dishId") Long dishId,
                       @Param("quantity") Integer quantity);

    /** 直接改数量（不是累加），数量由前端传入最终值 */
    @Update("UPDATE cart SET quantity = #{quantity} WHERE id = #{id} AND user_id = #{userId}")
    int updateQuantity(@Param("id") Long id, @Param("userId") Long userId,
                       @Param("quantity") Integer quantity);

    @Update("UPDATE cart SET checked = #{checked} WHERE id = #{id} AND user_id = #{userId}")
    int updateChecked(@Param("id") Long id, @Param("userId") Long userId,
                      @Param("checked") Integer checked);

    /** 全选 / 全不选 */
    @Update("UPDATE cart SET checked = #{checked} WHERE user_id = #{userId}")
    int updateAllChecked(@Param("userId") Long userId, @Param("checked") Integer checked);

    @Delete("DELETE FROM cart WHERE id = #{id} AND user_id = #{userId}")
    int delete(@Param("id") Long id, @Param("userId") Long userId);

    /** 下单成功后按商品清掉购物车里那一项 */
    @Delete("DELETE FROM cart WHERE user_id = #{userId} AND dish_id = #{dishId}")
    int deleteByDish(@Param("userId") Long userId, @Param("dishId") Long dishId);
}
