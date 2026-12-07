package com.hjj.petwash.user.mapper;

import com.hjj.petwash.user.entity.User;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 用户表 Mapper。
 *
 * 用注解方式（@Select / @Insert / @Update / @Delete）避免再建 XML。
 * 表在独立库 pet_user，通过 pet-user 自己的 DataSource 访问。
 *
 * 注意：列表查询刻意不 SELECT password —— 哈希不该离开服务边界，
 * 只有登录（selectByUsername）和改密（updatePassword）才需要它。
 */
@Mapper
public interface UserMapper {

    /**
     * 按用户名查询 —— 登录用。
     * username 有唯一索引，最多一条，但这里返回 User 而非单个字段，
     * 便于登录时拿 password 做校验、拿 id 签 token。
     */
    @Select("SELECT id, username, role, password, openid, name, phone, sex, " +
            "id_number AS idNumber, avatar, create_time AS createTime " +
            "FROM `user` WHERE username = #{username}")
    User selectByUsername(@Param("username") String username);

    /**
     * 按 id 查询 —— 供 getById 接口（order 通过 Feign 调用）。
     */
    @Select("SELECT id, username, password, openid, name, phone, sex, " +
            "id_number AS idNumber, avatar, create_time AS createTime " +
            "FROM `user` WHERE id = #{id}")
    User selectById(@Param("id") Long id);

    /**
     * 分页 + 关键字检索（用户名 / 姓名 / 手机号模糊匹配）。
     *
     * 动态 SQL 写在注解里要包一层 &lt;script&gt;，否则 MyBatis 不会把 &lt;if&gt; 当标签解析。
     * 不在 SQL 里拼字符串，全部走 #{} 预编译，避免注入。
     */
    @Select("<script>" +
            "SELECT id, username, name, phone, sex, id_number AS idNumber, avatar, " +
            "       create_time AS createTime " +
            "FROM `user` " +
            "<where>" +
            "  <if test='keyword != null and keyword != \"\"'>" +
            "    AND (username LIKE CONCAT('%', #{keyword}, '%') " +
            "      OR name LIKE CONCAT('%', #{keyword}, '%') " +
            "      OR phone LIKE CONCAT('%', #{keyword}, '%'))" +
            "  </if>" +
            "</where>" +
            " ORDER BY id DESC LIMIT #{size} OFFSET #{offset}" +
            "</script>")
    List<User> selectList(@Param("keyword") String keyword,
                          @Param("offset") int offset,
                          @Param("size") int size);

    /** 与 selectList 条件保持一致，用于分页总数 */
    @Select("<script>" +
            "SELECT COUNT(*) FROM `user` " +
            "<where>" +
            "  <if test='keyword != null and keyword != \"\"'>" +
            "    AND (username LIKE CONCAT('%', #{keyword}, '%') " +
            "      OR name LIKE CONCAT('%', #{keyword}, '%') " +
            "      OR phone LIKE CONCAT('%', #{keyword}, '%'))" +
            "  </if>" +
            "</where>" +
            "</script>")
    long countByKeyword(@Param("keyword") String keyword);

    /**
     * 新增用户。useGeneratedKeys 把自增主键回填到 user.id，
     * 这样插入后可以直接返回带 id 的对象，不用再查一次。
     */
    @Insert("INSERT INTO `user`(username, password, name, phone, sex, id_number, avatar) " +
            "VALUES(#{username}, #{password}, #{name}, #{phone}, #{sex}, #{idNumber}, #{avatar})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(User user);

    /**
     * 局部更新：只更新非 null 字段。
     * &lt;set&gt; 会自动去掉末尾多余的逗号；全为 null 时会生成非法 SQL，
     * 所以 Service 层必须保证至少有一个字段要改。
     */
    @Update("<script>" +
            "UPDATE `user` " +
            "<set>" +
            "  <if test='name != null'>name = #{name},</if>" +
            "  <if test='phone != null'>phone = #{phone},</if>" +
            "  <if test='sex != null'>sex = #{sex},</if>" +
            "  <if test='idNumber != null'>id_number = #{idNumber},</if>" +
            "  <if test='avatar != null'>avatar = #{avatar},</if>" +
            "  <if test='password != null'>password = #{password},</if>" +
            "</set>" +
            " WHERE id = #{id}" +
            "</script>")
    int update(User user);

    @Delete("DELETE FROM `user` WHERE id = #{id}")
    int deleteById(@Param("id") Long id);

    /**
     * 密码平滑迁移：老 MD5 密码登录成功后，升级成 BCrypt。
     */
    @Update("UPDATE `user` SET password = #{password} WHERE id = #{id}")
    int updatePassword(@Param("id") Long id, @Param("password") String password);
}
