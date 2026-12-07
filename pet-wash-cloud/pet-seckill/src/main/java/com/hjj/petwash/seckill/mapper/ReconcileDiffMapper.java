package com.hjj.petwash.seckill.mapper;

import com.hjj.petwash.seckill.entity.ReconcileDiff;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 对账差异表 Mapper（原生 MyBatis，注解写 SQL）。
 */
@Mapper
public interface ReconcileDiffMapper {

    @Insert("INSERT INTO reconcile_diff(biz_type, biz_key, expect_value, actual_value, diff, biz_date, status, remark) " +
            "VALUES(#{bizType}, #{bizKey}, #{expectValue}, #{actualValue}, #{diff}, #{bizDate}, #{status}, #{remark})")
    int insert(ReconcileDiff record);

    /** 当天需要人工处理的差异 */
    @Select("SELECT id, biz_type AS bizType, biz_key AS bizKey, expect_value AS expectValue, " +
            "actual_value AS actualValue, diff, biz_date AS bizDate, status, remark, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM reconcile_diff WHERE biz_date = CURDATE() AND status = 2 ORDER BY id DESC")
    List<ReconcileDiff> selectTodayPending();

    /** 当天的全部差异（用于巡检/报表） */
    @Select("SELECT id, biz_type AS bizType, biz_key AS bizKey, expect_value AS expectValue, " +
            "actual_value AS actualValue, diff, biz_date AS bizDate, status, remark, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM reconcile_diff WHERE biz_date = CURDATE() ORDER BY id DESC")
    List<ReconcileDiff> selectTodayAll();
}
