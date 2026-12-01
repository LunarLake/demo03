package com.wyc.demo03.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.wyc.demo03.common.SlotConflictException;
import com.wyc.demo03.config.SlotProperties;
import com.wyc.demo03.domain.DecisionPath;
import com.wyc.demo03.domain.ReservationStatus;
import com.wyc.demo03.domain.ReservationPolicy;
import com.wyc.demo03.mapper.RoomMaintenanceMapper;
import com.wyc.demo03.service.NotificationService;
import com.wyc.demo03.common.RoleConstant;
import com.wyc.demo03.domain.RuleContext;
import com.wyc.demo03.domain.RuleOutcome;
import com.wyc.demo03.domain.SlotCheck;
import com.wyc.demo03.domain.SlotSchema;
import com.wyc.demo03.domain.SlotUnit;
import com.wyc.demo03.entity.AttendanceRecord;
import com.wyc.demo03.entity.AuditLog;
import com.wyc.demo03.device.DeviceNotifier;
import com.wyc.demo03.entity.CreditLog;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.entity.ReservationSlot;
import com.wyc.demo03.entity.User;
import com.wyc.demo03.mapper.AuditLogMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.rule.RuleEngine;
import com.wyc.demo03.rule.RuleParamsProvider;
import com.wyc.demo03.service.AttendanceRecordService;
import com.wyc.demo03.service.CheckinCodeService;
import com.wyc.demo03.service.CreditService;
import com.wyc.demo03.service.MeetingRoomService;
import com.wyc.demo03.service.ReservationService;
import com.wyc.demo03.service.SlotService;
import com.wyc.demo03.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 预约业务实现（v2）。
 *
 * <h3>事务与并发</h3>
 * <ul>
 *   <li>所有状态变更走 {@code mapper.transit(...)} 的条件更新，靠 {@code WHERE status = 旧值}
 *       判断谁抢到；不做 {@code getById → set → updateById}。</li>
 *   <li>占用仲裁交给数据库唯一键：{@code insertUnits} 是一条多值 INSERT，撞键整条回滚，
 *       因此不会出现"插了一半"的占用。</li>
 *   <li>冲突时抛 {@link SlotConflictException} 让整个事务回滚 ——
 *       此时状态已经被改过，必须一起撤销，不能只回滚占用。</li>
 * </ul>
 *
 * <h3>取消的时间限制（与 v1 不同）</h3>
 * 已开始的预约不允许用户取消。v1 允许"只要没签到就能取消"，这会给爽约留后门：
 * 学生 14:05 发现赶不上，直接取消就能躲掉 −10 分的爽约认定。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationServiceImpl extends ServiceImpl<ReservationMapper, Reservation>
        implements ReservationService {

    /** 签到码连续输错上限。 */
    private static final int MAX_CHECKIN_ATTEMPTS = 5;

    private final AttendanceRecordService attendanceRecordService;
    private final MeetingRoomService meetingRoomService;
    private final UserService userService;
    private final SlotService slotService;
    private final CheckinCodeService checkinCodeService;
    private final CreditService creditService;
    private final RuleEngine ruleEngine;
    private final RuleParamsProvider ruleParamsProvider;
    private final SlotSchema slotSchema;
    private final SlotProperties slotProperties;
    private final AuditLogMapper auditLogMapper;
    private final com.wyc.demo03.mapper.UserMapper userMapper;
    private final Clock clock;
    private final DeviceNotifier deviceNotifier;
    private final RoomMaintenanceMapper roomMaintenanceMapper;
    private final NotificationService notifications;

    /** 预约 ID → 签到码输错次数（内存版，单实例部署适用）。 */
    private final ConcurrentMap<Long, AtomicInteger> checkInFailures = new ConcurrentHashMap<>();

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    // ====================================================================
    // 提交申请
    // ====================================================================
    @Override
    @Transactional(rollbackFor = Exception.class)
    public SubmitResult submit(Reservation form, Long userId, String role) {
        return submit(form, userId, role, false, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SubmitResult submit(Reservation form, Long userId, String role,
                               boolean overrideConfirmed, String overrideReason) {
        boolean direct = ReservationPolicy.booksDirectly(role);
        if (!direct) {
            // MySQL 的一致性读快照在首次普通查询时建立，必须先锁住同一提交人。
            userMapper.lockById(userId);
        }
        MeetingRoom room = meetingRoomService.getByIdForUpdate(form.getRoomId());
        LocalDateTime now = now();
        if (room == null) {
            return SubmitResult.fail("room_not_found", "房间不存在");
        }
        if (Integer.valueOf(1).equals(room.getRoomStatus())) {
            return SubmitResult.fail("room_maintenance", "该房间正在维护中，暂无法预约");
        }

        SlotCheck slotCheck = slotSchema.check(form.getStartTime(), form.getEndTime(), now);
        if (slotCheck.invalid()) {
            return SubmitResult.fail(slotCheck.code(), slotCheck.message());
        }

        if (roomMaintenanceMapper.hasOverlapForUpdate(form.getRoomId(), form.getStartTime(), form.getEndTime())) {
            return SubmitResult.fail("room_maintenance", "该时段与房间计划维护重叠，请另选时段");
        }
        List<SlotUnit> units = slotService.unitsOf(form.getStartTime(), form.getEndTime());
        // 只读预检：真正仲裁在 occupy() 的唯一键
        List<ReservationSlot> occupied = slotService.findOccupied(form.getRoomId(), units);

        if (hasUnindexedOverlap(form, occupied)) {
            return SubmitResult.fail("slot_conflict", "该时段与已有预约重叠，请改选其他时段");
        }
        if (direct) {
            return submitDirect(form, userId, role, room, units, occupied, overrideConfirmed, overrideReason);
        }
        return submitAsStudent(form, userId, role, room, slotCheck, units, occupied, now);
    }

    /** 学生路径：走三层规则。 */
    private SubmitResult submitAsStudent(Reservation form, Long userId, String role, MeetingRoom room,
                                         SlotCheck slotCheck, List<SlotUnit> units,
                                         List<ReservationSlot> occupied, LocalDateTime now) {
        int attendee = form.getAttendeeCount() == null ? 1 : form.getAttendeeCount();
        int capacity = room.getCapacity() == null ? 0 : room.getCapacity();

        RuleContext ctx = new RuleContext(
                role,
                slotCheck,
                !occupied.isEmpty(),
                attendee,
                capacity,
                form.getPurpose(),
                creditService.scoreOf(userId),
                baseMapper.countActiveViolation(userId) > 0,
                // 按「提交日」统计，不是按预约发生日：后者会让"今天 3 笔"退化成"每个目标日期 3 笔"
                baseMapper.countAutoPassOnDate(userId, now.toLocalDate().atStartOfDay(),
                        now.toLocalDate().plusDays(1).atStartOfDay()),
                units.size());

        RuleOutcome outcome = ruleEngine.evaluate(ctx);
        Reservation r = buildReservation(form, userId, attendee, now);
        r.setHitRuleCodes(joinCodes(outcome.hitRuleCodes()));

        switch (outcome.kind()) {
            case REJECT -> {
                r.setReservationStatus(ReservationStatus.REJECTED.code());
                r.setDecisionPath(DecisionPath.REJECTED_BASIC.name());
                r.setDecisionReason(outcome.message());
                r.setClosedAt(now);
                save(r);
                audit("STUDENT", AuditLog.Action.RESERVE, r.getId(),
                        "规则拒绝：" + outcome.firstRuleCode());
                return SubmitResult.fail(outcome.firstRuleCode(), outcome.message());
            }
            case FORCE_MANUAL -> {
                r.setReservationStatus(ReservationStatus.PENDING.code());
                r.setDecisionPath(DecisionPath.MANUAL_PENDING.name());
                // 判定说明必须落库：审批人需要直接看到"为什么进了人工"，
                // 而不是对着一串 E01_HEADCOUNT 去猜；申诉快照也依赖这段文案。
                r.setDecisionReason(outcome.message());
                save(r);
                audit("STUDENT", AuditLog.Action.RESERVE, r.getId(),
                        "转人工：" + outcome.firstRuleCode());
                return SubmitResult.ok(r.getId(), ReservationStatus.PENDING, outcome.message(), null);
            }
            default -> {
                r.setReservationStatus(ReservationStatus.APPROVED.code());
                r.setDecisionPath(DecisionPath.AUTO_PASS.name());
                r.setDecisionReason(outcome.message());
                r.setApprovedAt(now);
                save(r);
                // 先落库拿到 ID，再占位；占用失败会抛异常把这条记录一起回滚
                slotService.occupy(r.getId(), r.getRoomId(), units);
                String code = checkinCodeService.issue(r.getId());
                refreshScreen(r);
                audit("STUDENT", AuditLog.Action.RESERVE, r.getId(),
                        "自动通过：" + outcome.firstRuleCode());
                return SubmitResult.ok(r.getId(), ReservationStatus.APPROVED, outcome.message(), code);
            }
        }
    }

    /** 教师和管理员直接预约，按角色校验覆盖范围。 */
    private SubmitResult submitDirect(Reservation form, Long userId, String role, MeetingRoom room,
                                      List<SlotUnit> units, List<ReservationSlot> occupied,
                                      boolean overrideConfirmed, String submittedReason) {
        boolean admin = RoleConstant.ADMIN.equals(role);
        int attendee = form.getAttendeeCount() == null ? 1 : form.getAttendeeCount();
        if (attendee <= 0 || room.getCapacity() == null || attendee > room.getCapacity()) {
            return SubmitResult.fail("over_capacity",
                    "参会人数超过房间容量（" + room.getCapacity() + " 人）");
        }

        List<Reservation> owners = loadOwners(occupied);
        Map<Long, String> ownerRoles = loadRoles(owners);
        int leadHours = admin || owners.isEmpty() ? 0 : ruleParamsProvider.current().teacherOverrideHours();
        LocalDateTime now = now();

        for (Reservation owner : owners) {
            if (!owner.getStartTime().isBefore(form.getEndTime()) || !owner.getEndTime().isAfter(form.getStartTime())) {
                return SubmitResult.fail("slot_conflict", "该时段的占用与当前排期配置不一致，请改选其他时段");
            }
            String ownerRole = ownerRoles.get(owner.getUserId());
            if (userId.equals(owner.getUserId())) {
                return SubmitResult.fail("own_conflict", "你在该时段已有预约，请先取消原预约");
            }
            if (!ReservationPolicy.canOverrideRole(role, ownerRole)) {
                if (!admin && RoleConstant.TEACHER.equals(ownerRole)) {
                    return SubmitResult.fail("teacher_conflict", "该时段已有其他教师的预约，无法覆盖");
                }
                return SubmitResult.fail("override_role", "当前角色无权覆盖该预约");
            }
            if (owner.hasStarted(now) || owner.statusOrNull() == ReservationStatus.CHECKED_IN) {
                return SubmitResult.fail("override_started", "该预约已开始或已签到，无法覆盖");
            }
            if (!ReservationPolicy.canOverrideTime(owner, now, leadHours)) {
                return SubmitResult.fail("override_cutoff", admin ? "该预约当前无法覆盖"
                        : "学生原预约距离开始须超过 " + leadHours + " 小时才可覆盖");
            }
        }
        if (admin && !owners.isEmpty() && (!overrideConfirmed || !validCancellationReason(submittedReason))) {
            return SubmitResult.fail("override_confirmation_required", "请填写覆盖原因并确认取消原预约（最多 200 字）");
        }
        SlotCheck slotCheck = slotSchema.check(form.getStartTime(), form.getEndTime(), now);
        if (slotCheck.invalid()) {
            return SubmitResult.fail(slotCheck.code(), slotCheck.message());
        }
        String source = admin ? "ADMIN_OVERRIDE" : "TEACHER_OVERRIDE";
        String overrideReason = admin && !owners.isEmpty() ? submittedReason.strip() : "被教师的预约覆盖，请重新选择时段";
        for (Reservation owner : owners) {
            if (!cancelReservation(owner, source, overrideReason, userId, now)) {
                throw new IllegalStateException("覆盖失败：目标预约状态已变化，请刷新后重试");
            }
        }

        // 创建新预约，取消原预约和新占位在同一个事务中。
        Reservation r = buildReservation(form, userId, attendee, now);
        r.setReservationStatus(ReservationStatus.APPROVED.code());
        r.setDecisionPath((admin ? DecisionPath.ADMIN_DIRECT : DecisionPath.TEACHER_AUTO).name());
        r.setHitRuleCodes(owners.isEmpty() ? null : source + ":" + owners.size());
        String code = saveApproved(r, units, now);
        audit(actorName(userId), AuditLog.Action.RESERVE, r.getId(),
                owners.isEmpty() ? "直接预约" : "覆盖 " + owners.size() + " 笔预约");
        return SubmitResult.ok(r.getId(), ReservationStatus.APPROVED, "预约已生效", code);
    }

    // ====================================================================
    // 申诉替代预约
    // ====================================================================
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long reserveAppealReplacement(Reservation form, Long beneficiaryId, Long reviewerId) {
        MeetingRoom room = meetingRoomService.getByIdForUpdate(form.getRoomId());
        LocalDateTime now = now();
        if (room == null || !Integer.valueOf(0).equals(room.getRoomStatus())) {
            throw new IllegalArgumentException("替代预约的房间不存在或正在维护");
        }
        int attendee = form.getAttendeeCount() == null ? 1 : form.getAttendeeCount();
        if (attendee <= 0 || room.getCapacity() == null || attendee > room.getCapacity()) {
            throw new IllegalArgumentException("替代房间无法容纳原预约人数");
        }
        SlotCheck check = slotSchema.check(form.getStartTime(), form.getEndTime(), now);
        if (check.invalid()) {
            throw new IllegalArgumentException(check.message());
        }
        if (roomMaintenanceMapper.hasOverlapForUpdate(form.getRoomId(), form.getStartTime(), form.getEndTime())) {
            throw new IllegalArgumentException("替代时段与房间计划维护重叠");
        }
        List<SlotUnit> units = slotService.unitsOf(form.getStartTime(), form.getEndTime());
        if (!slotService.findOccupied(form.getRoomId(), units).isEmpty() || hasUnindexedOverlap(form, List.of())) {
            throw new IllegalStateException("替代时段已有预约，请另选时段");
        }
        Reservation replacement = buildReservation(form, beneficiaryId, attendee, now);
        replacement.setReservationStatus(ReservationStatus.APPROVED.code());
        replacement.setDecisionPath(DecisionPath.APPEAL_REBUILD.name());
        replacement.setApprovedBy(reviewerId);
        saveApproved(replacement, units, now);
        audit(actorName(reviewerId), AuditLog.Action.RESERVE, replacement.getId(), "申诉替代预约");
        return replacement.getId();
    }

    private String saveApproved(Reservation reservation, List<SlotUnit> units, LocalDateTime now) {
        reservation.setApprovedAt(now);
        save(reservation);
        slotService.occupy(reservation.getId(), reservation.getRoomId(), units);
        String code = checkinCodeService.issue(reservation.getId());
        refreshScreen(reservation);
        return code;
    }

    // ====================================================================
    // 人工批准 / 拒绝
    // ====================================================================
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ApproveResult approve(Long id, Long adminId) {
        Reservation r = getById(id);
        if (r == null) {
            return ApproveResult.fail("not_found", "预约不存在");
        }
        if (r.statusOrNull() != ReservationStatus.PENDING) {
            return ApproveResult.fail("state_changed", "该申请已被处理，请刷新后重试");
        }
        MeetingRoom room = meetingRoomService.getByIdForUpdate(r.getRoomId());
        r = baseMapper.findByIdForUpdate(id);
        if (r == null || r.statusOrNull() != ReservationStatus.PENDING) {
            return ApproveResult.fail("state_changed", "该申请已被处理，请刷新后重试");
        }
        LocalDateTime now = now();
        if (!now.isBefore(r.getStartTime())) {
            return ApproveResult.fail("expired", "预约开始时间已过，无法批准");
        }
        if (room == null) {
            return ApproveResult.fail("room_not_found", "该会议室不存在，无法批准");
        }
        if (!Integer.valueOf(0).equals(room.getRoomStatus())) {
            return ApproveResult.fail("room_maintenance", "该会议室当前不可用，无法批准");
        }
        int attendeeCount = r.getAttendeeCount() == null ? 1 : r.getAttendeeCount();
        if (attendeeCount <= 0) {
            return ApproveResult.fail("invalid_attendee_count", "该预约的参会人数无效，无法批准");
        }
        Integer capacity = room.getCapacity();
        if (capacity == null || capacity < attendeeCount) {
            return ApproveResult.fail("over_capacity", "该会议室当前容量不足，无法批准");
        }

        SlotCheck slotCheck = slotSchema.check(r.getStartTime(), r.getEndTime(), now);
        if (slotCheck.invalid()) {
            return ApproveResult.fail(slotCheck.code(), slotCheck.message());
        }
        if (roomMaintenanceMapper.hasOverlapForUpdate(r.getRoomId(), r.getStartTime(), r.getEndTime())) {
            return ApproveResult.fail("room_maintenance", "该时段与房间计划维护重叠，无法批准");
        }
        List<SlotUnit> units = slotService.unitsOf(r.getStartTime(), r.getEndTime());
        if (hasUnindexedOverlap(r, slotService.findOccupied(r.getRoomId(), units))) {
            return ApproveResult.fail("slot_conflict", "该时段与已有预约重叠，无法批准");
        }
        now = now();
        if (r.hasStarted(now)) {
            return ApproveResult.fail("expired", "预约开始时间已过，无法批准");
        }
        int claimed = baseMapper.transit(id, ReservationStatus.PENDING.code(),
                ReservationStatus.APPROVED.code(), DecisionPath.MANUAL_APPROVED.name(), null, null);
        if (claimed != 1) {
            return ApproveResult.fail("state_changed", "该申请已被其他人处理，请刷新后重试");
        }
        baseMapper.markApprover(id, adminId, now);

        // 冲突抛 SlotConflictException → 上面那次状态变更一起回滚
        slotService.occupy(id, r.getRoomId(), units);

        String code = checkinCodeService.issue(id);
        refreshScreen(r);
        audit("ADMIN", AuditLog.Action.APPROVE, id, "人工批准，签到码已签发");
        notifications.reservationApproved(r);
        return ApproveResult.ok(code);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reject(Long id, String reason, Long adminId) {
        if (reason != null && reason.length() > 200) {
            throw new IllegalArgumentException("拒绝原因不能超过200字");
        }
        Reservation r = baseMapper.findByIdForUpdate(id);
        if (r == null || r.statusOrNull() != ReservationStatus.PENDING) {
            throw new IllegalStateException("该申请不存在或已被处理，本次未执行拒绝");
        }
        String message = (reason == null || reason.isBlank())
                ? "该时段无法安排，如有疑问请联系管理员"
                : reason.trim();
        LocalDateTime now = now();

        if (r.hasStarted(now)) {
            throw new IllegalStateException("预约已开始，将由系统超时释放，无法人工拒绝");
        }
        int moved = baseMapper.transit(id, ReservationStatus.PENDING.code(),
                ReservationStatus.REJECTED.code(), DecisionPath.MANUAL_REJECTED.name(), message, now);
        if (moved != 1) {
            throw new IllegalStateException("该申请已被处理，本次未执行拒绝");
        }
        baseMapper.markApprover(id, adminId, now);
        // 待审批理论上没有占用与码，这里做成幂等清理，防止历史脏数据残留
        slotService.release(id);
        checkinCodeService.revoke(id);
        audit("ADMIN", AuditLog.Action.REJECT, id, "人工拒绝：" + message);
        notifications.reservationRejected(r, message);
    }

    // ====================================================================
    // 取消
    // ====================================================================
    @Override
    @Transactional(rollbackFor = Exception.class)
    public String cancel(Long reservationId, Long userId) {
        Reservation r = baseMapper.findByIdForUpdate(reservationId);
        if (r == null || !r.getUserId().equals(userId)) {
            return "not_owner";
        }
        ReservationStatus from = r.statusOrNull();
        if (from != ReservationStatus.PENDING && from != ReservationStatus.APPROVED) {
            return "invalid_status";
        }
        LocalDateTime now = now();
        if (!now.isBefore(r.getStartTime())) {
            // 已开始就不给取消入口：否则可以用"取消"规避爽约扣分
            return "already_started";
        }

        return cancelReservation(r, "USER", "用户取消", userId, now) ? "success" : "status_changed";
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelAsAdmin(Long reservationId, Long adminId, String reason) {
        User admin = adminId == null ? null : userService.getById(adminId);
        if (admin == null || !RoleConstant.ADMIN.equals(admin.getRole())) {
            throw new IllegalArgumentException("仅管理员可以取消他人的预约");
        }
        if (!validCancellationReason(reason)) {
            throw new IllegalArgumentException("请填写取消原因（最多 200 字）");
        }
        Reservation r = baseMapper.findByIdForUpdate(reservationId);
        if (r == null || r.statusOrNull() != ReservationStatus.APPROVED) {
            throw new IllegalStateException("只能取消已通过的预约，待审批申请请使用驳回");
        }
        User owner = userService.getById(r.getUserId());
        if (owner == null || !ReservationPolicy.canOverrideRole(RoleConstant.ADMIN, owner.getRole())) {
            throw new IllegalArgumentException("管理取消仅适用于学生或教师的预约");
        }
        LocalDateTime now = now();
        if (r.hasStarted(now)) {
            throw new IllegalStateException("预约已开始，无法取消");
        }
        if (!cancelReservation(r, "ADMIN", reason.strip(), adminId, now)) {
            throw new IllegalStateException("预约状态已变化，请刷新后重试");
        }
    }

    private boolean cancelReservation(Reservation r, String source, String reason, Long actorId, LocalDateTime now) {
        Long id = r.getId();
        if (baseMapper.transit(id, r.getReservationStatus(), ReservationStatus.CANCELED.code(), null, reason, now) != 1) {
            return false;
        }
        baseMapper.recordCancellation(id, source, actorId);
        slotService.release(id);
        checkinCodeService.revoke(id);
        refreshScreen(r);
        audit(actorName(actorId), AuditLog.Action.CANCEL, id, source + "：" + reason);
        if (!"USER".equals(source)) {
            notifications.reservationCanceled(r, source, reason);
        }
        return true;
    }

    private static boolean validCancellationReason(String reason) {
        return reason != null && !reason.isBlank() && reason.strip().length() <= 200;
    }

    // ====================================================================
    // 签到
    // ====================================================================
    @Override
    @Transactional(rollbackFor = Exception.class)
    public String checkIn(Long reservationId, Long userId, String code, String ip) {
        Reservation r = baseMapper.findByIdForUpdate(reservationId);
        if (r == null || !r.getUserId().equals(userId)) {
            return "error";
        }
        ReservationStatus status = r.statusOrNull();
        if (status == ReservationStatus.CHECKED_IN) {
            return "already_checked_in";
        }
        if (status != ReservationStatus.APPROVED) {
            return "error";
        }

        LocalDateTime now = now();
        // 窗口 [开始, min(开始+5分钟, 结束))：开始包含、截止不包含
        LocalDateTime windowStart = r.getStartTime();
        LocalDateTime windowEnd = slotProperties.checkinDeadline(windowStart, r.getEndTime());

        if (now.isBefore(windowStart)) {
            return "too_early";
        }
        if (!now.isBefore(windowEnd)) {
            checkInFailures.remove(reservationId);
            return "expired";
        }

        AtomicInteger failures = checkInFailures.get(reservationId);
        if (failures != null && failures.get() >= MAX_CHECKIN_ATTEMPTS) {
            return "too_many_attempts";
        }
        if (!checkinCodeService.verify(reservationId, code)) {
            checkInFailures.computeIfAbsent(reservationId, k -> new AtomicInteger()).incrementAndGet();
            return "wrong_code";
        }
        checkInFailures.remove(reservationId);

        // 抢占状态：并发下只有一笔能成功
        int moved = baseMapper.transit(reservationId, ReservationStatus.APPROVED.code(),
                ReservationStatus.CHECKED_IN.code(), null, null, null);
        if (moved != 1) {
            // 抢占失败有两种完全不同的含义：并发重复签到，或调度器刚好把它释放成超时/结束。
            // 一律回 already_checked_in 会让"其实已被判爽约"的用户以为自己签上了。
            Reservation latest = baseMapper.findByIdForUpdate(reservationId);
            ReservationStatus latestStatus = latest == null ? null : latest.statusOrNull();
            if (latestStatus == ReservationStatus.CHECKED_IN) {
                return "already_checked_in";
            }
            if (latestStatus == ReservationStatus.TIMEOUT_RELEASED) {
                return "expired";
            }
            return "error";
        }

        AttendanceRecord record = new AttendanceRecord();
        record.setReservationId(reservationId);
        record.setUserId(userId);
        record.setAttendStatus(1);
        record.setCheckInTime(now);
        record.setMethod("SCREEN_CODE");
        record.setIp(ip);
        attendanceRecordService.save(record);
        checkinCodeService.revoke(reservationId);

        audit("USER", AuditLog.Action.CHECKIN, reservationId, "首次签到成功");
        refreshScreen(r);
        // ★ 开机指令不在这里下发（BUG-004）：本方法处于事务中，若此时发布设备指令，
        //   可能出现"设备已经开锁、签到随后回滚"的不可逆错误。
        //   由控制器在本事务提交之后调用 AccessService.openAfterCheckIn()。
        return "success";
    }

    // ====================================================================
    // 定时任务
    // ====================================================================
    @Override
    @Transactional(rollbackFor = Exception.class)
    public int releasePendingStarted(LocalDateTime now) {
        // 待审批不占单元也没有签到码，批量条件更新即可
        int released = baseMapper.releaseExpiredPending(now);
        if (released > 0) {
            audit("SYSTEM", AuditLog.Action.RELEASE, null,
                    "待审批到开始时刻，批量释放 " + released + " 笔");
        }
        return released;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int releaseNoShow(LocalDateTime now) {
        LocalDateTime cutoff = now.minusMinutes(slotProperties.getCheckinWindowMinutes());
        List<Reservation> overdue = baseMapper.findCheckinOverdue(cutoff, now);
        int released = 0;
        String reason = "签到截止仍未签到，已自动释放";
        for (Reservation r : overdue) {
            int moved = baseMapper.transit(r.getId(), ReservationStatus.APPROVED.code(),
                    ReservationStatus.TIMEOUT_RELEASED.code(), null, reason, now);
            if (moved != 1) {
                continue;
            }
            slotService.release(r.getId());
            checkinCodeService.revoke(r.getId());
            refreshScreen(r);
            // 爽约扣分：同一预约同一原因由信用流水的唯一键兜底，重复扫描不会扣两次
            creditService.adjust(r.getUserId(), CreditLog.Reason.NO_SHOW, null,
                    r.getId(), null, "SYSTEM", "签到截止未签到");
            audit("SYSTEM", AuditLog.Action.RELEASE, r.getId(), "爽约释放");
            notifications.reservationReleasedForNoShow(r, reason);
            released++;
        }
        return released;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int finishExpired(LocalDateTime now) {
        List<Reservation> ending = baseMapper.findToFinish(now);
        int finished = 0;
        for (Reservation r : ending) {
            int moved = baseMapper.transit(r.getId(), ReservationStatus.CHECKED_IN.code(),
                    ReservationStatus.FINISHED.code(), null, null, now);
            if (moved != 1) {
                continue;
            }
            slotService.release(r.getId());
            checkinCodeService.revoke(r.getId());
            refreshScreen(r);
            creditService.adjust(r.getUserId(), CreditLog.Reason.ON_TIME_CHECKIN, null,
                    r.getId(), null, "SYSTEM", "按时签到并正常结束");
            audit("SYSTEM", AuditLog.Action.RELEASE, r.getId(), "到期结束");
            finished++;
        }
        return finished;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<Reservation> remindEnding(LocalDateTime now) {
        LocalDateTime until = now.plusMinutes(slotProperties.getRemindBeforeMinutes());
        List<Reservation> upcoming = baseMapper.findEndingSoon(now, until);
        List<Reservation> reminded = new ArrayList<>();
        for (Reservation r : upcoming) {
            if (baseMapper.markReminded(r.getId(), now) == 1) {
                reminded.add(r);
            }
        }
        return reminded;
    }

    // ====================================================================
    // 管理员手工认定（一期无传感器的补偿手段，见计划 Q1）
    // ====================================================================
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markOvertimeOccupancy(Long reservationId, Long adminId, String note) {
        Reservation r = getById(reservationId);
        if (r == null) {
            throw new IllegalArgumentException("预约不存在");
        }
        if ((r.statusOrNull() != ReservationStatus.CHECKED_IN && r.statusOrNull() != ReservationStatus.FINISHED)
                || !now().isAfter(r.getEndTime().plusMinutes(15))) {
            throw new IllegalArgumentException("只有已签到且超过预约结束 15 分钟的记录可认定超时占用");
        }
        ensurePersonalCreditApplies(r);
        boolean written = creditService.adjust(r.getUserId(), CreditLog.Reason.OVERTIME_OCCUPY, null,
                reservationId, null, actorName(adminId), penaltyNote(note));
        if (!written) {
            throw new IllegalStateException("该预约已认定过超时占用，不能重复扣分");
        }
        audit(actorName(adminId), AuditLog.Action.CREDIT_ADJUST, reservationId, "认定超时占用 −5");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markViolation(Long reservationId, Long adminId, String note) {
        Reservation r = getById(reservationId);
        if (r == null) {
            throw new IllegalArgumentException("预约不存在");
        }
        if (!r.hasStarted(now()) || (r.statusOrNull() != ReservationStatus.CHECKED_IN
                && r.statusOrNull() != ReservationStatus.FINISHED)) {
            throw new IllegalArgumentException("只有已签到的使用记录可认定违规使用");
        }
        ensurePersonalCreditApplies(r);
        boolean written = creditService.adjust(r.getUserId(), CreditLog.Reason.VIOLATION, null,
                reservationId, null, actorName(adminId), penaltyNote(note));
        if (!written) {
            throw new IllegalStateException("该预约已认定过违规，不能重复扣分");
        }
        audit(actorName(adminId), AuditLog.Action.CREDIT_ADJUST, reservationId, "认定违规使用 −20");
    }

    private void ensurePersonalCreditApplies(Reservation reservation) {
        if (userMapper.isAdministrator(reservation.getUserId())) {
            throw new IllegalArgumentException("管理员预约不参与个人信用扣分");
        }
    }

    private static String penaltyNote(String note) {
        if (note == null || note.isBlank() || note.trim().length() > 200) {
            throw new IllegalArgumentException("请填写 1 至 200 字的现场事实说明");
        }
        return note.trim();
    }

    /**
     * 同步设备屏幕。失败只记日志 —— 屏幕不更新不是业务失败，
     * 绝不能让一次 MQTT 抖动把刚批准的预约回滚掉。
     *
     * <p><b>传房间而不是传预约</b>（BUG-002）：事件里的这笔预约未必是此刻该上屏的那笔。
     * 例如 A 正在使用房间时批准三天后的 B，屏幕必须继续显示 A，否则 A 再次开门会被
     * 设备以 {@code ERR_BIND} 拒绝。该显示什么由 {@link DeviceNotifier} 按当前时刻重算。
     */
    private void refreshScreen(Reservation r) {
        if (r == null || r.getRoomId() == null) {
            return;
        }
        Runnable refresh = () -> {
            try {
                deviceNotifier.refresh(r.getRoomId());
            } catch (RuntimeException e) {
                log.warn("设备屏幕同步失败：reservation={} room={}", r.getId(), r.getRoomId(), e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    refresh.run();
                }
            });
        } else {
            refresh.run();
        }
    }

    private String actorName(Long userId) {
        if (userId == null) {
            return "SYSTEM";
        }
        User user = userService.getById(userId);
        return user == null ? String.valueOf(userId) : user.getUsername();
    }

    // ====================================================================
    // 查询
    // ====================================================================
    @Override
    public int countPendingOverdue(int dueHours) {
        return baseMapper.countPendingOverdue(
                LocalDateTime.now(clock).minusHours(Math.max(1, dueHours)).withNano(0));
    }

    @Override
    public List<Map<String, Object>> findApprovals() {
        return baseMapper.findApprovals();
    }

    @Override
    public List<Map<String, Object>> findUpcomingManagedReservations() {
        return baseMapper.findUpcomingManagedReservations(now());
    }

    @Override
    public List<Map<String, Object>> findRecentUsedReservations() {
        return baseMapper.findRecentUsedReservations();
    }

    @Override
    public List<Map<String, Object>> countByRoom() {
        return baseMapper.countByRoom();
    }

    @Override
    public List<Map<String, Object>> countByHour() {
        return baseMapper.countByHour();
    }

    @Override
    public IPage<Map<String, Object>> findByUserIdWithRoomPage(Page<?> page, Long userId, Integer statusGroup) {
        return baseMapper.findByUserIdWithRoomPage(page, userId, statusGroup);
    }

    @Override
    public Map<String, Object> findDetailById(Long id) {
        return baseMapper.findDetailById(id);
    }

    // ====================================================================
    // 私有辅助
    // ====================================================================

    private Reservation buildReservation(Reservation form, Long userId, int attendee, LocalDateTime submittedAt) {
        Reservation r = new Reservation();
        r.setUserId(userId);
        r.setRoomId(form.getRoomId());
        r.setStartTime(form.getStartTime());
        r.setEndTime(form.getEndTime());
        r.setAttendeeCount(attendee);
        r.setCreatedAt(submittedAt.withNano(0));
        String purpose = form.getPurpose();
        r.setPurpose(purpose == null || purpose.isBlank() ? null : purpose.trim());
        return r;
    }

    private boolean hasUnindexedOverlap(Reservation reservation, List<ReservationSlot> occupied) {
        List<Long> overlaps = baseMapper.findOverlappingIdsForUpdate(reservation.getRoomId(),
                reservation.getStartTime(), reservation.getEndTime());
        var indexedIds = occupied.stream().map(ReservationSlot::getReservationId)
                .collect(java.util.stream.Collectors.toSet());
        return !indexedIds.containsAll(overlaps);
    }

    /** 由占用行反查占位者，去重后按 ID 取回预约实体。 */
    private List<Reservation> loadOwners(List<ReservationSlot> occupied) {
        if (occupied.isEmpty()) {
            return List.of();
        }
        List<Long> ids = occupied.stream().map(ReservationSlot::getReservationId).distinct().toList();
        List<Reservation> owners = baseMapper.findByIds(ids);
        return owners == null ? List.of() : owners;
    }

    /** userId → role，用于判断冲突方是否教师。 */
    private Map<Long, String> loadRoles(List<Reservation> owners) {
        if (owners.isEmpty()) {
            return Map.of();
        }
        List<Long> userIds = owners.stream().map(Reservation::getUserId).distinct().toList();
        List<User> users = userService.listByIds(userIds);
        Map<Long, String> roles = new HashMap<>();
        if (users != null) {
            for (User u : users) {
                roles.put(u.getId(), u.getRole());
            }
        }
        return roles;
    }

    private static String joinCodes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return null;
        }
        String joined = String.join(",", codes);
        return joined.length() > 200 ? joined.substring(0, 200) : joined;
    }

    private void audit(String actor, AuditLog.Action action, Long targetId, String detail) {
        AuditLog log = new AuditLog();
        log.setActor(actor);
        log.setAction(action.name());
        log.setTargetType("RESERVATION");
        log.setTargetId(targetId);
        log.setDetail(detail != null && detail.length() > 500 ? detail.substring(0, 500) : detail);
        log.setCreatedAt(now());
        auditLogMapper.insert(log);
    }
}
