package com.wyc.demo03.integration;

import com.wyc.demo03.common.SlotConflictException;
import com.wyc.demo03.domain.ReservationStatus;
import com.wyc.demo03.domain.RuleParamKey;
import com.wyc.demo03.domain.SlotSchema;
import com.wyc.demo03.entity.CheckinCode;
import com.wyc.demo03.entity.Appeal;
import com.wyc.demo03.service.AppealService;
import com.wyc.demo03.service.NotificationService;
import com.wyc.demo03.service.RoomBoardService;
import com.wyc.demo03.service.RoomMaintenanceService;
import com.wyc.demo03.service.RuleConfigService;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.entity.User;
import com.wyc.demo03.mapper.CheckinCodeMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.mapper.ReservationSlotMapper;
import com.wyc.demo03.service.ReservationService;
import com.wyc.demo03.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真库集成测试：验证 Mapper 的 SQL 与数据库唯一键在真实 MySQL 上确实按设计工作。
 *
 * <p>单测把 Mapper 全 mock 掉了，证明不了"多值 INSERT 撞唯一键时整条回滚"这类
 * 数据库侧行为 —— 而这正是并发安全的地基，必须在真库上验一次。
 *
 * <p>命名遵循 Surefire 约定（{@code *Test}）以便随 {@code mvn test} 一起跑。
 * 前提是本机 MySQL 已按 {@code sql/schema-v2.sql} 初始化。每个用例在事务内执行并回滚，
 * 不污染开发库。
 */
@org.springframework.test.context.ActiveProfiles({"local", "test"})
@SpringBootTest
@Transactional
class ReservationFlowIntegrationTest {

    @Autowired
    private ReservationService reservationService;
    @Autowired
    private ReservationMapper reservationMapper;
    @Autowired
    private ReservationSlotMapper slotMapper;
    @Autowired
    private CheckinCodeMapper checkinCodeMapper;
    @Autowired
    private UserService userService;

    @Autowired private AppealService appealService;
    @Autowired private NotificationService notifications;
    @Autowired private RoomMaintenanceService maintenance;
    @Autowired private RoomBoardService board;
    @Autowired private RuleConfigService rules;
    @Autowired private SlotSchema slotSchema;

    private User student;
    private User teacher;
    private Long adminId;

    /** 用一个较远的日期，避免撞上开发库里已有数据。 */
    private LocalDateTime slotStart;

    @BeforeEach
    void setUp() {
        student = userService.lambdaQuery().eq(User::getUsername, "student01").one();
        teacher = userService.lambdaQuery().eq(User::getUsername, "teacher01").one();
        User admin = userService.lambdaQuery().eq(User::getUsername, "admin01").one();
        assertNotNull(student, "集成测试依赖 init 数据里的 student01");
        assertNotNull(teacher, "集成测试依赖 init 数据里的 teacher01");
        assertNotNull(admin, "集成测试依赖 init 数据里的 admin01");
        adminId = admin.getId();
        slotStart = LocalDate.now().plusDays(5).atTime(10, 0);
    }

    private Reservation form(int attendee) {
        Reservation r = new Reservation();
        r.setRoomId(1L);
        r.setStartTime(slotStart);
        r.setEndTime(slotStart.plusHours(1));
        r.setAttendeeCount(attendee);
        return r;
    }

    private Reservation insertApprovedNow() {
        Reservation r = new Reservation();
        r.setUserId(student.getId());
        r.setRoomId(1L);
        r.setStartTime(LocalDateTime.now().withSecond(0).withNano(0));
        r.setEndTime(r.getStartTime().plusHours(1));
        r.setAttendeeCount(2);
        r.setReservationStatus(ReservationStatus.APPROVED.code());
        reservationMapper.insert(r);
        return r;
    }

    // ====================================================================

    @Test
    @DisplayName("自动通过：写入 4 个单元 + 1 条有效签到码")
    void autoApproveWritesSlotsAndCode() {
        var result = reservationService.submit(form(3), student.getId(), "STUDENT");

        assertTrue(result.accepted());
        assertEquals(ReservationStatus.APPROVED, result.status());
        assertNotNull(result.checkInCode());

        assertEquals(4, slotMapper.findByReservationId(result.reservationId()).size(),
                "10:00–11:00 应占 4 个单元");
        CheckinCode code = checkinCodeMapper.findByReservationId(result.reservationId());
        assertNotNull(code);
        assertNull(code.getRevokedAt(), "有效预约的签到码不应被撤销");
    }

    @Test
    @DisplayName("AC-04：两笔待审批可以并存于同一单元，且都不占单元")
    void pendingApplicationsCoexist() {
        var first = reservationService.submit(form(5), student.getId(), "STUDENT");
        var second = reservationService.submit(form(5), student.getId(), "STUDENT");

        assertEquals(ReservationStatus.PENDING, first.status());
        assertEquals(ReservationStatus.PENDING, second.status());
        assertEquals(0, slotMapper.findByDate(slotStart.toLocalDate()).size(),
                "待审批绝不应该写占用单元");
    }

    @Test
    @DisplayName("AC-05：第一笔批准占住单元，第二笔批准撞唯一键并整条回滚")
    void secondApprovalConflicts() {
        var first = reservationService.submit(form(5), student.getId(), "STUDENT");
        var second = reservationService.submit(form(5), student.getId(), "STUDENT");

        var approved = reservationService.approve(first.reservationId(), adminId);
        assertTrue(approved.ok(), "第一笔应批准成功");

        assertThrows(SlotConflictException.class,
                () -> reservationService.approve(second.reservationId(), adminId),
                "第二笔撞上已占用单元，必须抛冲突异常让事务回滚");
        assertFalse(reservationService.approve(first.reservationId(), adminId).ok());

        var notices = notifications.unread(student.getId()).stream()
                .filter(n -> n.title().equals("预约已通过")).toList();
        assertEquals(1, notices.size(), "只有成功批准的申请才发送通知，重复审批不再发送");
        var notice = notices.get(0);
        assertEquals("/my-reservations?status=1", notice.destination());
        assertTrue(notice.message().contains("门禁屏幕"));
        assertFalse(notice.message().contains(approved.checkInCode()));
    }

    @Test
    void manualRejectionNotifiesApplicantWithReasonOnce() {
        var pending = reservationService.submit(form(5), student.getId(), "STUDENT");
        assertEquals(ReservationStatus.PENDING, pending.status());

        reservationService.reject(pending.reservationId(), "请调整参会人数", adminId);
        assertThrows(IllegalStateException.class,
                () -> reservationService.reject(pending.reservationId(), "重复驳回", adminId));

        var notices = notifications.unread(student.getId()).stream()
                .filter(n -> n.title().equals("预约已被驳回")).toList();
        assertEquals(1, notices.size());
        assertTrue(notices.get(0).message().contains("请调整参会人数"));
        assertEquals("/my-reservations?status=2", notices.get(0).destination());
    }

    @Test
    void actualOverlapBlocksWhenOldSlotIndexesDoNotMatch() {
        var pending = reservationService.submit(form(5), student.getId(), "STUDENT");
        Reservation legacy = form(3);
        legacy.setUserId(student.getId());
        legacy.setReservationStatus(ReservationStatus.APPROVED.code());
        reservationMapper.insert(legacy);
        slotMapper.insert(com.wyc.demo03.entity.ReservationSlot.of(legacy.getId(), 1L,
                slotStart.toLocalDate(), 0));

        assertEquals("slot_conflict", reservationService.submit(form(3), student.getId(), "STUDENT").errorCode());
        assertEquals("slot_conflict", reservationService.approve(pending.reservationId(), adminId).errorCode());
        assertEquals(ReservationStatus.PENDING.code(),
                reservationMapper.selectById(pending.reservationId()).getReservationStatus());
    }

    @Test
    @DisplayName("唯一键真的会挡住重复占用：单行插入同一单元直接 1062")
    void uniqueKeyRejectsDuplicateSlot() {
        var created = reservationService.submit(form(3), student.getId(), "STUDENT");
        List<com.wyc.demo03.entity.ReservationSlot> slots =
                slotMapper.findByReservationId(created.reservationId());
        assertFalse(slots.isEmpty());

        com.wyc.demo03.entity.ReservationSlot clash = com.wyc.demo03.entity.ReservationSlot.of(
                999_999L, 1L, slotStart.toLocalDate(), slots.get(0).getSlotIndex());

        assertThrows(DuplicateKeyException.class, () -> slotMapper.insert(clash),
                "同一房间同一天同一单元只能有一条占用");
    }

    @Test
    @DisplayName("取消：释放全部单元、撤销签到码、记录取消来源")
    void cancelReleasesSlotsAndRevokesCode() {
        var result = reservationService.submit(form(3), student.getId(), "STUDENT");
        assertEquals(4, slotMapper.findByReservationId(result.reservationId()).size());

        assertEquals("success", reservationService.cancel(result.reservationId(), student.getId()));

        assertEquals(0, slotMapper.findByReservationId(result.reservationId()).size(),
                "取消必须释放全部单元");
        assertNotNull(checkinCodeMapper.findByReservationId(result.reservationId()).getRevokedAt(),
                "取消必须撤销签到码");

        Reservation after = reservationMapper.selectById(result.reservationId());
        assertEquals(ReservationStatus.CANCELED.code(), after.getReservationStatus());
        assertEquals("USER", after.getCancelSource());
        assertEquals("用户取消", after.getDecisionReason());
        assertNotNull(after.getClosedAt());
    }

    @Test
    @DisplayName("教师覆盖：学生预约转已取消并释放单元，教师预约占住同一单元")
    void teacherOverridesStudent() {
        var studentResult = reservationService.submit(form(3), student.getId(), "STUDENT");
        assertEquals(ReservationStatus.APPROVED, studentResult.status());

        int index = slotSchema.indexOf(slotStart);
        String overrideKey = RuleParamKey.TEACHER_OVERRIDE_HOURS.name();
        rules.publish(Map.of(overrideKey, "168"), adminId, "调整教师覆盖时限");
        var restricted = board.build(slotStart.toLocalDate(), teacher.getId(), "TEACHER");
        assertEquals(168, restricted.teacherOverrideHours());
        assertFalse(restricted.rooms().get(0).slots().get(index).actionable());
        var denied = reservationService.submit(form(3), teacher.getId(), "TEACHER");
        assertEquals("override_cutoff", denied.errorCode());
        assertTrue(denied.message().contains("超过 168 小时"));

        rules.publish(Map.of(overrideKey, "2"), adminId, "恢复默认覆盖时限");
        var available = board.build(slotStart.toLocalDate(), teacher.getId(), "TEACHER");
        assertEquals(2, available.teacherOverrideHours());
        assertTrue(available.rooms().get(0).slots().get(index).actionable());
        var teacherResult = reservationService.submit(form(3), teacher.getId(), "TEACHER");
        assertTrue(teacherResult.accepted(), "教师应能覆盖尚未开始的学生预约");

        Reservation canceled = reservationMapper.selectById(studentResult.reservationId());
        assertEquals(ReservationStatus.CANCELED.code(), canceled.getReservationStatus());
        assertEquals("TEACHER_OVERRIDE", canceled.getCancelSource());
        assertEquals(teacher.getId(), canceled.getCancelActorId());
        assertTrue(notifications.unread(student.getId()).stream()
                .anyMatch(n -> n.title().equals("预约已被教师覆盖")));
        assertEquals(0, slotMapper.findByReservationId(studentResult.reservationId()).size());
        assertEquals(4, slotMapper.findByReservationId(teacherResult.reservationId()).size());
    }

    @Test
    void acceptedReservationAppealCanCloseWithOnlyReviewNote() {
        var original = reservationService.submit(form(3), student.getId(), "STUDENT");
        assertTrue(original.approvedImmediately());
        assertTrue(reservationService.submit(form(3), teacher.getId(), "TEACHER").approvedImmediately());
        Appeal appeal = appealService.submit(student.getId(), Appeal.TargetType.RESERVATION,
                original.reservationId(), "希望重新安排时间", null);

        Appeal decided = appealService.decide(appeal.getId(), adminId, Appeal.Status.REVOKED, "请自行重新预约");

        assertEquals(Appeal.Status.REVOKED.name(), decided.getStatus());
        assertEquals("请自行重新预约", decided.getReviewNote());
        assertNull(decided.getReplacementReservationId());
    }

    @Test
    void adminOverrideRequiresConfirmationAndAllowsAppealWithReplacement() {
        var original = reservationService.submit(form(3), teacher.getId(), "TEACHER");
        assertTrue(original.approvedImmediately());

        var unconfirmed = reservationService.submit(form(3), adminId, "ADMIN");
        assertEquals("override_confirmation_required", unconfirmed.errorCode());
        assertNull(checkinCodeMapper.findByReservationId(original.reservationId()).getRevokedAt());

        var replacementByAdmin = reservationService.submit(form(3), adminId, "ADMIN", true, "校级活动用房");
        assertTrue(replacementByAdmin.approvedImmediately());
        var canceled = reservationMapper.selectById(original.reservationId());
        assertEquals("ADMIN_OVERRIDE", canceled.getCancelSource());
        assertEquals(adminId, canceled.getCancelActorId());
        assertNotNull(checkinCodeMapper.findByReservationId(original.reservationId()).getRevokedAt());
        assertTrue(slotMapper.findByReservationId(original.reservationId()).isEmpty());
        assertEquals(4, slotMapper.findByReservationId(replacementByAdmin.reservationId()).size());

        Appeal appeal = appealService.submit(teacher.getId(), Appeal.TargetType.RESERVATION,
                original.reservationId(), "原预约需用于教学", null);
        assertThrows(IllegalStateException.class,
                () -> appealService.decide(appeal.getId(), adminId, Appeal.Status.UPHELD, "维持"));
        Long reviewer = userService.lambdaQuery().eq(User::getUsername, "admin02").one().getId();
        Appeal decided = appealService.decide(appeal.getId(), reviewer, Appeal.Status.REVOKED,
                "已协调后一时段", new AppealService.Replacement(1L, slotStart.plusHours(1), slotStart.plusHours(2)));
        Reservation recovered = reservationMapper.selectById(decided.getReplacementReservationId());
        assertEquals(teacher.getId(), recovered.getUserId());
        assertEquals(ReservationStatus.APPROVED, recovered.statusOrNull());
        assertEquals(4, slotMapper.findByReservationId(recovered.getId()).size());
        assertEquals(ReservationStatus.CANCELED, reservationMapper.selectById(canceled.getId()).statusOrNull());
        assertTrue(notifications.unread(teacher.getId()).stream()
                .anyMatch(n -> n.message().contains("已安排替代预约")));
    }

    @Test
    void maintenanceListsConflictsThenBlocksOnlyOverlappingSlots() {
        var pending = reservationService.submit(form(5), student.getId(), "STUDENT");
        assertEquals(ReservationStatus.PENDING, pending.status());
        assertEquals(List.of(pending.reservationId()), maintenance.schedule(1L, slotStart, slotStart.plusHours(1),
                "定期检修", adminId).stream().map(Reservation::getId).toList());
        assertEquals("success", reservationService.cancel(pending.reservationId(), student.getId()));
        assertTrue(maintenance.schedule(1L, slotStart, slotStart.plusHours(1), "定期检修", adminId).isEmpty());
        assertEquals("room_maintenance", reservationService.submit(form(3), adminId, "ADMIN").errorCode());
        var room = board.build(slotStart.toLocalDate(), adminId, "ADMIN").rooms().stream()
                .filter(row -> row.roomId().equals(1L)).findFirst().orElseThrow();
        assertEquals(4, room.slots().stream().filter(slot -> slot.state().equals("CLOSED")).count());
        Reservation adjacent = form(3);
        adjacent.setStartTime(slotStart.plusHours(1));
        adjacent.setEndTime(slotStart.plusHours(2));
        assertTrue(reservationService.submit(adjacent, adminId, "ADMIN").approvedImmediately());
    }

    @Test
    @DisplayName("签到只能成功一次：第二次返回 already_checked_in，且只留一条签到记录")
    void checkInIsSingleShot() {
        Reservation r = insertApprovedNow();
        CheckinCode code = new CheckinCode();
        code.setReservationId(r.getId());
        code.setCode("4321");
        code.setIssuedAt(LocalDateTime.now());
        checkinCodeMapper.insert(code);

        assertEquals("success", reservationService.checkIn(r.getId(), student.getId(), "4321", "127.0.0.1"));
        assertEquals("already_checked_in",
                reservationService.checkIn(r.getId(), student.getId(), "4321", "127.0.0.1"));

        Reservation after = reservationMapper.selectById(r.getId());
        assertEquals(ReservationStatus.CHECKED_IN.code(), after.getReservationStatus());
        assertNotNull(checkinCodeMapper.findByReservationId(r.getId()).getRevokedAt(),
                "签到成功后应撤销签到码");
    }

    @Test
    @DisplayName("我的预约分页 SQL 能取到房间名与签到码别名")
    void myReservationsQueryWorks() {
        var created = reservationService.submit(form(3), student.getId(), "STUDENT");
        var page = reservationService.findByUserIdWithRoomPage(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 10),
                student.getId(), null);

        assertFalse(page.getRecords().isEmpty());
        Map<String, Object> row = page.getRecords().stream()
                .filter(m -> created.reservationId().equals(((Number) m.get("id")).longValue()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("刚提交的预约应出现在我的预约列表中"));
        assertNotNull(row.get("roomName"), "必须带出房间名");
        assertNotNull(row.get("checkInCode"), "必须带出签到码（别名 checkInCode）");
    }

    @Test
    @DisplayName("待审批列表带出判定路径与命中规则，供管理员看到「为什么进了人工」")
    void approvalsExposeDecisionInfo() {
        reservationService.submit(form(5), student.getId(), "STUDENT");
        List<Map<String, Object>> approvals = reservationService.findApprovals();

        assertFalse(approvals.isEmpty());
        Map<String, Object> row = approvals.get(0);
        assertEquals("MANUAL_PENDING", row.get("decision_path"));
        assertEquals("E01_HEADCOUNT", row.get("hit_rule_codes"));
    }
}
