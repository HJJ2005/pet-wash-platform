package com.hjj.petwash.notification.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 消息消费幂等表。
 *
 * 逻辑很简单：想处理一条消息，先往这张表插一条记录。
 *   - 插入成功（返回 1）→ 第一次见这条消息，可以处理
 *   - 插入冲突（返回 0）→ 已经处理过了，跳过
 *
 * 依赖于 uk_biz_group(biz_key, consumer_group) 这个唯一索引：
 * 同一个订单 + 同一个消费组，全局只能有一条记录。
 */
@Mapper
public interface MqConsumeLogMapper {

    /**
     * INSERT IGNORE：主键/唯一键冲突时不报错，只返回影响行数 0。
     *
     * 为什么不用先 SELECT 再 INSERT：
     * 并发下两个消费线程可能同时查到「不存在」，然后都去插 —— 
     * 只有数据库的唯一索引能真正裁决。这和 关单用
     * `UPDATE ... WHERE status = 1` 是同一个思路。
     */
    @Insert("INSERT IGNORE INTO mq_consume_log(biz_key, consumer_group, action) " +
            "VALUES(#{bizKey}, #{consumerGroup}, #{action})")
    int tryInsert(@Param("bizKey") String bizKey,
                  @Param("consumerGroup") String consumerGroup,
                  @Param("action") String action);
}
