package com.hjj.petwash.order.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;

/**
 * 订单明细 Mapper（同一个 pet_order 库）。
 *
 * 和 orders 在同一个数据库、同一个连接里，所以它和订单主表的
 * 一致性由本地事务保证——真正跨库的是"库存扣减"，那才是分布式事务要解决的。
 */
@Mapper
public interface OrderDetailMapper {

    /**
     * 写一条订单明细。
     *
     * amount 存的是**行小计**（单价 × 数量），不是单价。
     *
     * 为什么：明细列表展示时用户会把每行的金额加起来核对总额。
     * 存单价的话，买 3 件 128 的服务会看到「128 × 3」但加出来是 384，
     * 和订单里的 256 对不上，用户会以为算错了。
     * 存小计则是 256 × 1 行，明细合计恰好等于订单原价。
     */
    @Insert("INSERT INTO order_detail(name, order_id, dish_id, number, amount) " +
            "VALUES(#{name}, #{orderId}, #{dishId}, #{number}, #{amount})")
    int insert(@Param("name") String name,
               @Param("orderId") Long orderId,
               @Param("dishId") Long dishId,
               @Param("number") Integer number,
               @Param("amount") BigDecimal amount);

    /** 查某笔订单的明细（前端订单详情用） */
    @org.apache.ibatis.annotations.Select(
            "SELECT id, name, order_id AS orderId, dish_id AS dishId, " +
            "       number, amount FROM order_detail WHERE order_id = #{orderId}")
    java.util.List<java.util.Map<String, Object>> selectByOrderId(@Param("orderId") Long orderId);
}
