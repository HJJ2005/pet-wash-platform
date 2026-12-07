package com.hjj.petwash.seckill.mapper;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 消费幂等表。
 *
 * 用的是「先插一条，插不进去就是处理过」的老办法：
 *   INSERT IGNORE + 唯一索引 (biz_key, consumer_group)
 *
 * 返回 1 = 第一次处理，可以继续业务
 * 返回 0 = 重复消息，直接跳过
 */
@Mapper
public interface MqConsumeLogMapper {

    @Insert("INSERT IGNORE INTO mq_consume_log(biz_key, consumer_group, action) " +
            "VALUES(#{bizKey}, #{consumerGroup}, #{action})")
    int tryInsert(@Param("bizKey") String bizKey,
                  @Param("consumerGroup") String consumerGroup,
                  @Param("action") String action);

    /** 清空某张券的幂等记录（仅本地压测重置用） */
    @Delete("DELETE FROM mq_consume_log WHERE biz_key LIKE CONCAT('SE', #{couponId}, '-%')")
    int deleteByCoupon(@Param("couponId") Long couponId);
}
