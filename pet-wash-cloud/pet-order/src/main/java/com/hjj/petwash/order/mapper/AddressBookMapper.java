package com.hjj.petwash.order.mapper;

import com.hjj.petwash.order.entity.AddressBook;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 收货地址 Mapper（原生 MyBatis 注解）。
 *
 * 【越权防护】所有按 id 操作的语句都带 user_id 条件。
 * 只按 id 删/改的话，改一下 URL 里的 id 就能操作别人的地址 ——
 * 这类水平越权是电商项目最常见的漏洞。
 */
@Mapper
public interface AddressBookMapper {

    String COLUMNS = "id, user_id AS userId, consignee, phone, province, city, district, " +
            "detail, label, is_default AS isDefault, create_time AS createTime, " +
            "update_time AS updateTime";

    @Select("SELECT " + COLUMNS + " FROM address_book WHERE user_id = #{userId} " +
            "ORDER BY is_default DESC, update_time DESC")
    List<AddressBook> selectByUser(@Param("userId") Long userId);

    /** 按 id + user_id 查 —— 越权防护的入口，查不到即为不存在或不属于你 */
    @Select("SELECT " + COLUMNS + " FROM address_book WHERE id = #{id} AND user_id = #{userId}")
    AddressBook selectByIdAndUser(@Param("id") Long id, @Param("userId") Long userId);

    @Select("SELECT " + COLUMNS + " FROM address_book WHERE user_id = #{userId} AND is_default = 1")
    AddressBook selectDefault(@Param("userId") Long userId);

    @Select("SELECT COUNT(*) FROM address_book WHERE user_id = #{userId}")
    int countByUser(@Param("userId") Long userId);

    @Insert("INSERT INTO address_book(user_id, consignee, phone, province, city, district, " +
            "detail, label, is_default) VALUES(#{userId}, #{consignee}, #{phone}, #{province}, " +
            "#{city}, #{district}, #{detail}, #{label}, #{isDefault})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(AddressBook addressBook);

    /** 修改内容，不碰 is_default —— 默认与否只走 setDefault，避免两条路径都能改默认 */
    @Update("<script>UPDATE address_book SET consignee = #{consignee}, phone = #{phone}, " +
            "province = #{province}, city = #{city}, district = #{district}, detail = #{detail}, " +
            "label = #{label} WHERE id = #{id} AND user_id = #{userId}</script>")
    int update(AddressBook addressBook);

    @Delete("DELETE FROM address_book WHERE id = #{id} AND user_id = #{userId}")
    int delete(@Param("id") Long id, @Param("userId") Long userId);

    /**
     * 把该用户除 excludeId 之外的默认地址清掉。
     *
     * 【顺序不能反】必须先清后设：
     * 先设新默认再清旧的，中间会同时存在两条 is_default=1，
     * 直接撞 uk_user_default 唯一索引报 Duplicate entry。
     */
    @Update("UPDATE address_book SET is_default = 0 " +
            "WHERE user_id = #{userId} AND is_default = 1 AND id <> #{excludeId}")
    int clearDefaultExcept(@Param("userId") Long userId, @Param("excludeId") Long excludeId);

    @Update("UPDATE address_book SET is_default = 1 WHERE id = #{id} AND user_id = #{userId}")
    int markDefault(@Param("id") Long id, @Param("userId") Long userId);

    /** 删除默认地址后，把最近修改的一条顶上，避免用户没有默认地址 */
    @Update("UPDATE address_book SET is_default = 1 WHERE id = (" +
            "SELECT id FROM (SELECT id FROM address_book WHERE user_id = #{userId} " +
            "ORDER BY update_time DESC LIMIT 1) t) AND user_id = #{userId}")
    int promoteLatest(@Param("userId") Long userId);
}
