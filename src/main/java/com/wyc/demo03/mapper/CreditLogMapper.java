package com.wyc.demo03.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wyc.demo03.entity.CreditLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface CreditLogMapper extends BaseMapper<CreditLog> {

    /** 某个申诉是否已经产生过对冲流水（保证对冲幂等）。 */
    @Select("SELECT COUNT(*) FROM t_credit_log WHERE appeal_id = #{appealId}")
    int countByAppealId(@Param("appealId") Long appealId);

    /** 流水合计。信用分 = clamp(100 + SUM(delta), 0, 100)。 */
    @Select("SELECT COALESCE(SUM(delta), 0) FROM t_credit_log WHERE user_id = #{userId}")
    int sumDelta(@Param("userId") Long userId);

    // 先持有对应信用账户的锁，再用当前读绕过外层 REPEATABLE READ 的旧快照。
    @Select("SELECT COALESCE(SUM(delta), 0) FROM t_credit_log FORCE INDEX (idx_user_time) "
            + "WHERE user_id = #{userId} FOR UPDATE")
    int sumDeltaForUpdate(@Param("userId") Long userId);

    @Select("SELECT id FROM t_credit_log FORCE INDEX (idx_user_time) "
            + "WHERE user_id = #{userId} AND created_at >= #{since} AND reason_code = #{reasonCode} AND delta < 0 "
            + "LIMIT 1 FOR UPDATE")
    Long findRecentDeductionForUpdate(@Param("userId") Long userId,
                                      @Param("reasonCode") String reasonCode,
                                      @Param("since") LocalDateTime since);

    @Select("SELECT id FROM t_credit_log FORCE INDEX (idx_user_time) "
            + "WHERE user_id = #{userId} AND created_at >= #{since} AND (delta < 0 OR reason_code = 'CLEAN_30D') "
            + "LIMIT 1 FOR UPDATE")
    Long findCleanAwardBlockerForUpdate(@Param("userId") Long userId, @Param("since") LocalDateTime since);

    /** 分页用的流水明细，附带预约、房间和该笔扣分的申诉状态。 */
    @Select("SELECT c.*, r.start_time, r.end_time, m.room_name AS roomName, "
            + "a.id AS credit_appeal_id, a.status AS credit_appeal_status "
            + "FROM t_credit_log c "
            + "LEFT JOIN t_reservation r ON r.id = c.reservation_id "
            + "LEFT JOIN t_meeting_room m ON m.id = r.room_id "
            + "LEFT JOIN t_appeal a ON a.user_id = c.user_id AND a.target_type = 'CREDIT' AND a.target_id = c.id "
            + "WHERE c.user_id = #{userId} ORDER BY c.created_at DESC LIMIT #{offset}, #{size}")
    List<Map<String, Object>> findPage(@Param("userId") Long userId,
                                       @Param("offset") int offset,
                                       @Param("size") int size);
}
