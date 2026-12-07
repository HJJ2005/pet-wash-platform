package com.hjj.petwash.catalog.mapper;

import com.hjj.petwash.catalog.entity.Dish;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 服务项目（dish）读写。
 *
 * 列表查询**不走缓存**：列表的失效条件太宽（任意一条数据变更都要清整个列表），
 * 收益低、复杂度高；只有单条详情才用 cache-aside。
 */
@Mapper
public interface DishMapper {

    String COLUMNS =
            "id, name, subtitle, category, price, spec, stock_show AS stockShow, " +
            "duration_minutes AS durationMinutes, " +
            "suit_for AS suitFor, includes, notice, description, status";

    @Select("SELECT " + COLUMNS + " FROM dish WHERE id = #{id}")
    Dish selectById(@Param("id") Long id);

    /**
     * 分页 + 名称模糊搜索。
     * 注解里写动态 SQL 必须包 &lt;script&gt;，否则 &lt;if&gt; 会被当成普通文本。
     */
    @Select("<script>" +
            "SELECT " + COLUMNS + " FROM dish " +
            "<where>" +
            "  <if test='keyword != null and keyword != \"\"'>" +
            "    AND (name LIKE CONCAT('%', #{keyword}, '%') " +
            "      OR subtitle LIKE CONCAT('%', #{keyword}, '%'))" +
            "  </if>" +
            "</where>" +
            " ORDER BY id DESC LIMIT #{size} OFFSET #{offset}" +
            "</script>")
    List<Dish> selectList(@Param("keyword") String keyword,
                          @Param("offset") int offset,
                          @Param("size") int size);

    @Select("<script>" +
            "SELECT COUNT(*) FROM dish " +
            "<where>" +
            "  <if test='keyword != null and keyword != \"\"'>" +
            "    AND (name LIKE CONCAT('%', #{keyword}, '%') " +
            "      OR subtitle LIKE CONCAT('%', #{keyword}, '%'))" +
            "  </if>" +
            "</where>" +
            "</script>")
    long countByKeyword(@Param("keyword") String keyword);

    /** 新增时把自增主键回填到 dish.id */
    @Insert("INSERT INTO dish(name, subtitle, price, duration_minutes, suit_for, " +
            "includes, notice, description, status) " +
            "VALUES(#{name}, #{subtitle}, #{price}, #{durationMinutes}, #{suitFor}, " +
            "#{includes}, #{notice}, #{description}, #{status})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Dish dish);

    /** 局部更新：只改非 null 字段 */
    @Update("<script>" +
            "UPDATE dish " +
            "<set>" +
            "  <if test='name != null'>name = #{name},</if>" +
            "  <if test='subtitle != null'>subtitle = #{subtitle},</if>" +
            "  <if test='price != null'>price = #{price},</if>" +
            "  <if test='durationMinutes != null'>duration_minutes = #{durationMinutes},</if>" +
            "  <if test='suitFor != null'>suit_for = #{suitFor},</if>" +
            "  <if test='includes != null'>includes = #{includes},</if>" +
            "  <if test='notice != null'>notice = #{notice},</if>" +
            "  <if test='description != null'>description = #{description},</if>" +
            "  <if test='status != null'>status = #{status},</if>" +
            "</set>" +
            " WHERE id = #{id}" +
            "</script>")
    int update(Dish dish);

    @Delete("DELETE FROM dish WHERE id = #{id}")
    int deleteById(@Param("id") Long id);
}
