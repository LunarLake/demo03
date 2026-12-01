package com.wyc.demo03.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wyc.demo03.entity.Reservation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface ReservationMapper extends BaseMapper<Reservation> {

    // ====================================================================
    // 状态迁移：守卫式更新
    // ====================================================================
    /**
     * 带前置状态的原子迁移。返回 1 表示抢到，0 表示状态已被别人改过。
     *
     * <p>所有状态变更都必须走这里，禁止 {@code getById → setStatus → updateById} 的三段式：
     * 后者在并发下会互相覆盖，而且无法判断"是谁赢了"。
     *
     * <p>用 {@code COALESCE} 而不是直接赋值，是为了让"只设置一次"的字段
     * （终止时刻、原因）在后续迁移中不被 null 冲掉。
     */
    @Update("UPDATE t_reservation SET "
            + "reservation_status = #{to}, "
            + "decision_path = COALESCE(#{decisionPath}, decision_path), "
            + "decision_reason = COALESCE(#{reason}, decision_reason), "
            + "closed_at = COALESCE(#{closedAt}, closed_at), "
            + "version = version + 1 "
            + "WHERE id = #{id} AND reservation_status = #{from}")
    int transit(@Param("id") Long id,
                @Param("from") int from,
                @Param("to") int to,
                @Param("decisionPath") String decisionPath,
                @Param("reason") String reason,
                @Param("closedAt") LocalDateTime closedAt);

    @Select("SELECT * FROM t_reservation WHERE id = #{id} FOR UPDATE")
    Reservation findByIdForUpdate(@Param("id") Long id);

    /** 记录取消来源（用户/教师覆盖/管理员）。只在取消路径上调用一次。 */
    @Update("UPDATE t_reservation SET cancel_source = #{source}, cancel_actor_id = #{actorId} "
            + "WHERE id = #{id} AND cancel_source IS NULL")
    int recordCancellation(@Param("id") Long id, @Param("source") String source, @Param("actorId") Long actorId);

    /** 记录人工审核人与时刻（仅在管理员批准/拒绝后调用）。 */
    @Update("UPDATE t_reservation SET approved_by = #{approvedBy}, approved_at = #{approvedAt} "
            + "WHERE id = #{id} AND approved_by IS NULL")
    int markApprover(@Param("id") Long id,
                     @Param("approvedBy") Long approvedBy,
                     @Param("approvedAt") LocalDateTime approvedAt);

    /** 登记"已提醒"，条件更新保证只提醒一次。 */
    @Update("UPDATE t_reservation SET reminded_at = #{at} "
            + "WHERE id = #{id} AND reminded_at IS NULL")
    int markReminded(@Param("id") Long id, @Param("at") LocalDateTime at);

    /** 任何状态的预约都会阻止房间硬删除。 */
    @Select("SELECT EXISTS (SELECT 1 FROM t_reservation WHERE room_id = #{roomId})")
    boolean hasReservationsForRoom(@Param("roomId") Long roomId);

    // ====================================================================
    // 我的预约
    // ====================================================================
    String ROOM_NAME_WITH_FALLBACK = "COALESCE(m.room_name, CONCAT('会议室 #', r.room_id, '（已不存在）'))";

    /**
     * 当前用户的预约分页，附带房间名与签到状态。
     *
     * <p>{@code statusGroup} 语义（与页面 Tab 对应）：
     * null=全部；0=待审批；1=已通过；6=已签到；2=终止（已拒绝/已取消/超时释放/已结束）。
     */
    @Select("<script>" +
            "SELECT r.*, " + ROOM_NAME_WITH_FALLBACK + " AS roomName, ar.attend_status, ar.check_in_time, " +
            "       cc.code AS checkInCode, cc.revoked_at AS codeRevokedAt " +
            "FROM t_reservation r " +
            "LEFT JOIN t_meeting_room m ON r.room_id = m.id " +
            "LEFT JOIN t_attendance_record ar ON r.id = ar.reservation_id " +
            "LEFT JOIN t_checkin_code cc ON r.id = cc.reservation_id " +
            "WHERE r.user_id = #{userId} " +
            "<choose>" +
            "<when test='statusGroup == 2'>AND r.reservation_status IN (2, 3, 5, 7)</when>" +
            "<when test='statusGroup != null'>AND r.reservation_status = #{statusGroup}</when>" +
            "</choose>" +
            " ORDER BY r.start_time DESC" +
            "</script>")
    IPage<Map<String, Object>> findByUserIdWithRoomPage(Page<?> page,
                                                        @Param("userId") Long userId,
                                                        @Param("statusGroup") Integer statusGroup);

    // ====================================================================
    // 审批
    // ====================================================================
    /** 待审批列表：带判定路径与命中规则，供管理员看到"为什么进了人工"。 */
    @Select("SELECT r.*, u.name AS userName, u.role AS userRole, m.room_name AS roomName, m.capacity AS capacity "
            + "FROM t_reservation r "
            + "JOIN t_user u ON r.user_id = u.id "
            + "JOIN t_meeting_room m ON r.room_id = m.id "
            + "WHERE r.reservation_status = 0 ORDER BY r.start_time ASC")
    List<Map<String, Object>> findApprovals();

    /** 超过办结时限仍未处理的待审批数量（首页/审批页预警用）。 */
    @Select("SELECT COUNT(*) FROM t_reservation "
            + "WHERE reservation_status = 0 AND created_at < #{deadline}")
    int countPendingOverdue(@Param("deadline") LocalDateTime deadline);

    /**
     * 某用户「提交日」当天已自动通过的笔数（附加规则"每日不超过 3 笔"用）。
     *
     * <p>按 {@code created_at}（提交时刻）而不是 {@code start_time}（预约发生日）统计：
     * 按后者会把"今天最多自动通过 3 笔"变成"每个目标日期 3 笔"，
     * 用户给下周连约 3 笔后，下下周仍能再约 3 笔，上限形同虚设。
     */
    @Select("SELECT COUNT(*) FROM t_reservation "
            + "WHERE user_id = #{userId} AND decision_path = 'AUTO_PASS' "
            + "  AND created_at >= #{dayStart} AND created_at < #{dayEnd}")
    int countAutoPassOnDate(@Param("userId") Long userId,
                            @Param("dayStart") LocalDateTime dayStart,
                            @Param("dayEnd") LocalDateTime dayEnd);

    // ====================================================================
    // 定时任务扫描
    // ====================================================================
    /**
     * 签到截止仍未签到的「已通过」预约。
     *
     * @param cutoff 现在减去签到窗口长度，预约已结束时也视为签到截止
     */
    @Select("SELECT r.* FROM t_reservation r "
            + "WHERE r.reservation_status = 1 AND (r.start_time <= #{cutoff} OR r.end_time <= #{now}) "
            + "  AND NOT EXISTS (SELECT 1 FROM t_attendance_record a "
            + "                  WHERE a.reservation_id = r.id AND a.attend_status = 1)")
    List<Reservation> findCheckinOverdue(@Param("cutoff") LocalDateTime cutoff, @Param("now") LocalDateTime now);

    /** 已到开始时刻仍未处理的待审批申请：批量置为超时释放。 */
    @Update("UPDATE t_reservation SET reservation_status = 5, closed_at = #{now}, version = version + 1 "
            + "WHERE reservation_status = 0 AND start_time <= #{now}")
    int releaseExpiredPending(@Param("now") LocalDateTime now);

    /** 已签到且到达结束时刻的预约。未签到的预约由爽约扫描处理。 */
    @Select("SELECT * FROM t_reservation "
            + "WHERE reservation_status = 6 AND end_time <= #{now}")
    List<Reservation> findToFinish(@Param("now") LocalDateTime now);

    /** 即将结束且尚未提醒过的预约。 */
    @Select("SELECT * FROM t_reservation "
            + "WHERE reservation_status IN (1, 6) AND reminded_at IS NULL "
            + "  AND end_time <= #{until} AND end_time > #{now}")
    List<Reservation> findEndingSoon(@Param("now") LocalDateTime now,
                                     @Param("until") LocalDateTime until);

    /**
     * 房间<b>当前这一时刻</b>正在生效的预约（BUG-002 的核心查询）。
     *
     * <p>口径：有效占用状态（已通过 / 已签到）且 {@code now ∈ [start_time, end_time)}。
     * 未来的预约不算 —— 屏幕绑到未来预约会让正在使用房间的人开不了门。
     *
     * <p>正常情况最多一笔（单元唯一键保证）。若历史脏数据出现多笔，取开始最早的。
     */
    @Select("SELECT * FROM t_reservation "
            + "WHERE room_id = #{roomId} AND reservation_status IN (1, 6) "
            + "  AND start_time <= #{now} AND end_time > #{now} "
            + "ORDER BY start_time LIMIT 1")
    Reservation findCurrentForRoom(@Param("roomId") Long roomId, @Param("now") LocalDateTime now);

    @Select("SELECT * FROM t_reservation WHERE room_id = #{roomId} AND reservation_status = 1 "
            + "AND start_time > #{now} AND start_time < #{dayEnd} ORDER BY start_time, id LIMIT 1")
    Reservation findNextForRoom(@Param("roomId") Long roomId, @Param("now") LocalDateTime now,
                                @Param("dayEnd") LocalDateTime dayEnd);

    // ====================================================================
    // 查询 / 统计
    // ====================================================================

    /**
     * 某日仍在进行中的预约（待审批 / 已通过 / 已签到），按开始时间升序。
     *
     * <p>排期板用它区分"我的"与"别人的"：占用表里只有 reservationId，
     * 要判断归属还得回到预约表。一次取全天而不是逐格查，避免 112 次查询。
     */
    @Select("SELECT * FROM t_reservation "
            + "WHERE reservation_status IN (0, 1, 6) "
            + "  AND start_time < #{dayEnd} AND end_time > #{dayStart} "
            + "ORDER BY start_time")
    List<Reservation> findActiveOnDate(@Param("dayStart") LocalDateTime dayStart,
                                       @Param("dayEnd") LocalDateTime dayEnd);

    /** 实际时间冲突也要检查，旧占用序号可能来自不同的时段配置。 */
    @Select("SELECT id FROM t_reservation WHERE room_id = #{roomId} AND reservation_status IN (1, 6) "
            + "AND start_time < #{end} AND end_time > #{start} FOR UPDATE")
    List<Long> findOverlappingIdsForUpdate(@Param("roomId") Long roomId, @Param("start") LocalDateTime start,
                                           @Param("end") LocalDateTime end);

    /** 管理取消列表，按开始时间排序。 */
    @Select("SELECT r.id, r.start_time, r.end_time, u.name AS userName, u.role AS userRole, " + ROOM_NAME_WITH_FALLBACK
            + " AS roomName FROM t_reservation r JOIN t_user u ON u.id = r.user_id "
            + "LEFT JOIN t_meeting_room m ON m.id = r.room_id "
            + "WHERE r.reservation_status = 1 AND r.start_time > #{now} AND u.role IN ('STUDENT', 'TEACHER') "
            + "ORDER BY r.start_time, r.id")
    List<Map<String, Object>> findUpcomingManagedReservations(@Param("now") LocalDateTime now);

    @Select("SELECT * FROM t_reservation WHERE room_id = #{roomId} AND reservation_status IN (0, 1, 6) "
            + "AND start_time < #{end} AND end_time > #{start} ORDER BY start_time, id FOR UPDATE")
    List<Reservation> findMaintenanceConflicts(@Param("roomId") Long roomId, @Param("start") LocalDateTime start,
                                                @Param("end") LocalDateTime end);

    /** 供管理员查找最近实际使用过的预约。 */
    @Select("SELECT r.id, r.start_time, r.end_time, u.name AS userName, " + ROOM_NAME_WITH_FALLBACK
            + " AS roomName FROM t_reservation r JOIN t_user u ON u.id = r.user_id "
            + "LEFT JOIN t_meeting_room m ON m.id = r.room_id "
            + "WHERE r.reservation_status IN (6, 7) ORDER BY r.start_time DESC, r.id DESC LIMIT 50")
    List<Map<String, Object>> findRecentUsedReservations();

    /** 预约详情：含房间、申请人、签到记录、签到码。 */
    @Select("SELECT r.*, u.name AS userName, u.role AS userRole, " + ROOM_NAME_WITH_FALLBACK
            + " AS roomName, m.capacity AS capacity, "
            + "       ar.attend_status, ar.check_in_time AS checkInTime, ar.ip AS checkInIp, "
            + "       cc.code AS checkInCode, cc.revoked_at AS codeRevokedAt "
            + "FROM t_reservation r "
            + "JOIN t_user u ON r.user_id = u.id "
            + "LEFT JOIN t_meeting_room m ON r.room_id = m.id "
            + "LEFT JOIN t_attendance_record ar ON r.id = ar.reservation_id "
            + "LEFT JOIN t_checkin_code cc ON r.id = cc.reservation_id "
            + "WHERE r.id = #{id}")
    Map<String, Object> findDetailById(@Param("id") Long id);

    /** 按房间统计预约量（管理端图表）。 */
    @Select("SELECT " + ROOM_NAME_WITH_FALLBACK + " AS label, COUNT(*) AS count FROM t_reservation r "
            + "LEFT JOIN t_meeting_room m ON r.room_id = m.id "
            + "WHERE r.reservation_status IN (1, 6, 7) GROUP BY label ORDER BY count DESC")
    List<Map<String, Object>> countByRoom();

    /** 按小时统计预约分布。 */
    @Select("SELECT HOUR(start_time) AS label, COUNT(*) AS count FROM t_reservation "
            + "WHERE reservation_status IN (1, 6, 7) GROUP BY HOUR(start_time) ORDER BY label ASC")
    List<Map<String, Object>> countByHour();

    /** 某用户是否存在未被申诉撤销的违规记录（基础规则 B06）。 */
    @Select("SELECT COUNT(*) FROM t_credit_log c "
            + "WHERE c.user_id = #{userId} AND c.reason_code = 'VIOLATION' "
            + "  AND NOT EXISTS (SELECT 1 FROM t_appeal a "
            + "                  WHERE a.target_type = 'CREDIT' AND a.target_id = c.id "
            + "                    AND a.status = 'REVOKED')")
    int countActiveViolation(@Param("userId") Long userId);

    /**
     * 按 ID 锁定教师本次可能覆盖的预约，取得锁后再检查开始时间。
     *
     * <p>不用 MyBatis-Plus 的 {@code selectByIds}：那是个内部方法，随版本改签名，
     * 单测里 stub 起来脆。这里写成显式 SQL，行为固定、可测。
     */
    @Select("<script>"
            + "SELECT * FROM t_reservation WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + " AND reservation_status IN (1, 6) ORDER BY id FOR UPDATE</script>")
    List<Reservation> findByIds(@Param("ids") List<Long> ids);

    /** 在指定时间之后有过"已结束"预约的用户（"30 日无爽约"加分的候选集）。 */
    @Select("SELECT DISTINCT r.user_id FROM t_reservation r JOIN t_user u ON u.id = r.user_id "
            + "WHERE r.reservation_status = 7 AND r.closed_at >= #{since} AND u.role IN ('STUDENT', 'TEACHER')")
    List<Long> findUsersFinishedSince(@Param("since") LocalDateTime since);
}
