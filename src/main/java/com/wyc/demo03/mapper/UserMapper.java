package com.wyc.demo03.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wyc.demo03.entity.User;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserMapper extends BaseMapper<User> {
    @Select("SELECT * FROM t_user WHERE username=#{username}")
    User findByUsername(String username);

    @Update("""
            <script>
              UPDATE t_user
              <set>
                <if test="name != null">name = #{name},</if>
                <if test="email != null">email = #{email},</if>
              </set>
              WHERE id = #{id}
            </script>
            """)
    int updateProfileFields(@Param("id") Long id, @Param("name") String name, @Param("email") String email);

    @Update("""
            UPDATE t_user SET password = #{newHash}
            WHERE id = #{id} AND CAST(password AS BINARY) = CAST(#{oldHash} AS BINARY)
            """)
    int updatePasswordIfCurrent(@Param("id") Long id, @Param("oldHash") String oldHash,
                                @Param("newHash") String newHash);

    /**
     * 对用户行加排他锁，把"同一用户的并发提交"串行化。
     *
     * <p>每日自动通过上限是"读计数 → 判断 → 写入"三步：不加锁时两个标签页可以
     * 同时读到 count=2 并各自通过，实际落地 4 笔。锁随提交事务一起释放。
     * 只锁自己那一行，不影响其他用户。
     */
    @Select("SELECT id FROM t_user WHERE id = #{id} FOR UPDATE")
    Long lockById(@Param("id") Long id);

    @Select("SELECT EXISTS(SELECT 1 FROM t_user WHERE id = #{id} AND role = 'ADMIN')")
    boolean isAdministrator(@Param("id") Long id);
}
