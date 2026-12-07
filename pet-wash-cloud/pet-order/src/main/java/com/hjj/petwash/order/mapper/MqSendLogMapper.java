package com.hjj.petwash.order.mapper;

import com.hjj.petwash.order.entity.MqSendLog;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 本地消息表 Mapper。
 *
 * 四个动作对应消息的一生：
 *   落表（待发送）→ 发送成功（标记 1）→ 发送失败（标记 2）→ 定时任务捞出来补发
 */
@Mapper
public interface MqSendLogMapper {

    /**
     * 落表。用 ON DUPLICATE KEY UPDATE 而不是纯 INSERT：
     * 同一个订单重复下单（被幂等挡住之前）可能写两次，这里让它幂等地重置为待发送。
     */
    @Insert("INSERT INTO mq_send_log(biz_key, topic, tag, payload, status) " +
            "VALUES(#{bizKey}, #{topic}, #{tag}, #{payload}, 0) " +
            "ON DUPLICATE KEY UPDATE payload = #{payload}, status = 0, update_time = NOW()")
    int upsert(@Param("bizKey") String bizKey,
               @Param("topic") String topic,
               @Param("tag") String tag,
               @Param("payload") String payload);

    @Update("UPDATE mq_send_log SET status = 1, error_msg = NULL, update_time = NOW() " +
            "WHERE biz_key = #{bizKey} AND topic = #{topic} AND tag = #{tag}")
    int markSuccess(@Param("bizKey") String bizKey,
                    @Param("topic") String topic,
                    @Param("tag") String tag);

    @Update("UPDATE mq_send_log SET status = 2, retry_count = retry_count + 1, " +
            "error_msg = #{errorMsg}, update_time = NOW() " +
            "WHERE biz_key = #{bizKey} AND topic = #{topic} AND tag = #{tag}")
    int markFailed(@Param("bizKey") String bizKey,
                   @Param("topic") String topic,
                   @Param("tag") String tag,
                   @Param("errorMsg") String errorMsg);

    /**
     * 捞出需要补发的记录。
     *
     * 三个条件都不能少：
     *   status IN (0,2)     —— 待发送或发送失败
     *   retry_count < max   —— 别无限重试（超过就留给人工）
     *   update_time < now-delay —— 给正常发送一点时间，别刚落表就抢着补发
     *
     * 用 update_time 而不是 create_time：补发一次后 update_time 会刷新，
     * 这样才能形成「失败 → 等 60 秒 → 再试」的节奏，而不是每秒狂刷。
     */
    @Select("SELECT id, biz_key AS bizKey, topic, tag, payload, status, " +
            "retry_count AS retryCount, error_msg AS errorMsg, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM mq_send_log " +
            "WHERE status IN (0, 2) AND retry_count < #{maxRetry} " +
            "AND update_time < DATE_SUB(NOW(), INTERVAL #{delaySeconds} SECOND) " +
            "ORDER BY id LIMIT 20")
    List<MqSendLog> selectPending(@Param("maxRetry") int maxRetry,
                                  @Param("delaySeconds") int delaySeconds);

    /**
     * 统计已经重试到上限、但仍是失败状态的记录数。
     *
     * 这批记录不会再被 selectPending 捞到，等于「永久卡住」——
     * 如果没有这个计数，消息丢了也没人知道。
     * 生产环境应该把它接到监控指标上并配告警。
     */
    @Select("SELECT COUNT(*) FROM mq_send_log WHERE status = 2 AND retry_count >= #{maxRetry}")
    int countExceeded(@Param("maxRetry") int maxRetry);
}
