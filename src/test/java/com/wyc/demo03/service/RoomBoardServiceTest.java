package com.wyc.demo03.service;

import com.wyc.demo03.domain.ReservationStatus;
import com.wyc.demo03.domain.SlotSchema;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.entity.ReservationSlot;
import com.wyc.demo03.mapper.MeetingRoomMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.mapper.RoomMaintenanceMapper;
import com.wyc.demo03.mapper.ReservationSlotMapper;
import com.wyc.demo03.rule.RuleParamsProvider;
import com.wyc.demo03.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 排期板状态聚合。
 *
 * <p>这块逻辑的价值全在"优先级"上：同一格可能同时"被占着"和"超出可预约天数"，
 * 先说哪个决定了用户看到什么。判错顺序就会出现"我的预约显示成别人的"、
 * "维护中的房间还能点"这类直接误导操作的问题。
 */
@ExtendWith(MockitoExtension.class)
class RoomBoardServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 20);
    private static final LocalDateTime NOW = TODAY.atTime(9, 0);
    private static final Long ME = 7L;

    @Mock private MeetingRoomMapper meetingRoomMapper;
    @Mock private ReservationMapper reservationMapper;
    @Mock private ReservationSlotMapper reservationSlotMapper;
    @Mock private CreditService creditService;
    @Mock private com.wyc.demo03.mapper.UserMapper userMapper;

    private final SlotSchema schema = SlotSchema.of(8 * 60, 22 * 60, 15, 1, 16, 7);
    private final MutableClock clock = MutableClock.at(NOW);
    private RoomBoardService service;

    private MeetingRoom roomA;
    private MeetingRoom roomB;

    @BeforeEach
    void setUp() {
        service = serviceWithSchema(schema);

        roomA = new MeetingRoom();
        roomA.setId(1L);
        roomA.setRoomName("研讨室A");
        roomA.setCapacity(6);
        roomA.setRoomStatus(0);

        roomB = new MeetingRoom();
        roomB.setId(2L);
        roomB.setRoomName("研讨室B");
        roomB.setCapacity(6);
        roomB.setRoomStatus(1); // 维护中

        lenient().when(meetingRoomMapper.selectList(any())).thenReturn(List.of(roomA, roomB));
        lenient().when(reservationSlotMapper.findByDate(any())).thenReturn(List.of());
        lenient().when(reservationMapper.findActiveOnDate(any(), any())).thenReturn(List.of());
    }

    private RoomBoardService serviceWithSchema(SlotSchema slotSchema) {
        return new RoomBoardService(meetingRoomMapper, reservationMapper,
                reservationSlotMapper, slotSchema, clock, RuleParamsProvider.defaults(), creditService, userMapper, mock(RoomMaintenanceMapper.class));
    }

    private Reservation reservation(long id, long userId, int status,
                                    LocalDateTime start, LocalDateTime end) {
        Reservation r = new Reservation();
        r.setId(id);
        r.setUserId(userId);
        r.setRoomId(1L);
        r.setReservationStatus(status);
        r.setStartTime(start);
        r.setEndTime(end);
        return r;
    }

    private ReservationSlot slot(long reservationId, int index) {
        return ReservationSlot.of(reservationId, 1L, TODAY.plusDays(1), index);
    }

    @Test
    @DisplayName("R04 教师能覆盖尚未开始的学生预约，学生自己看不到可点")
    void teacherCanOverrideUnstartedOthers() {
        LocalDate day = TODAY.plusDays(1);
        when(reservationSlotMapper.findByDate(day)).thenReturn(List.of(slot(200L, 40)));
        when(reservationMapper.findActiveOnDate(any(), any())).thenReturn(List.of(
                reservation(200L, 8L, ReservationStatus.APPROVED.code(),
                        day.atTime(18, 0), day.atTime(18, 30))));

        assertFalse(slotAt(service.build(day, ME, "STUDENT"), 0, 40).actionable(),
                "学生不能动别人的占用");

        com.wyc.demo03.entity.User owner = new com.wyc.demo03.entity.User();
        owner.setId(8L);
        owner.setRole("STUDENT");
        when(userMapper.selectByIds(List.of(8L))).thenReturn(List.of(owner));
        RoomBoardService.Board teacherBoard = service.build(day, ME, "TEACHER");
        assertEquals("OCCUPIED", slotAt(teacherBoard, 0, 40).state());
        assertTrue(slotAt(teacherBoard, 0, 40).actionable(), "教师应能覆盖未开始的预约");
        assertNull(teacherBoard.limits(), "教师直接通过路径不使用学生信用或转审规则");

        owner.setRole("ADMIN");
        assertFalse(slotAt(service.build(day, ME, "TEACHER"), 0, 40).actionable());
        owner.setRole("TEACHER");
        assertFalse(slotAt(service.build(day, ME, "TEACHER"), 0, 40).actionable());
    }

    @Test
    @DisplayName("R04 已开始的预约教师也不能覆盖：人可能已经在房间里了")
    void teacherCannotOverrideStarted() {
        when(reservationSlotMapper.findByDate(TODAY)).thenReturn(List.of(
                ReservationSlot.of(201L, 1L, TODAY, 4)));
        when(reservationMapper.findActiveOnDate(any(), any())).thenReturn(List.of(
                reservation(201L, 8L, ReservationStatus.APPROVED.code(),
                        TODAY.atTime(9, 0), TODAY.atTime(9, 30))));

        RoomBoardService.Board board = service.build(TODAY, ME, "TEACHER");

        assertEquals("OCCUPIED", slotAt(board, 0, 4).state());
        assertFalse(slotAt(board, 0, 4).actionable(), "已开始就不能覆盖");
    }

    private RoomBoardService.Slot slotAt(RoomBoardService.Board board, int roomIndex, int index) {
        return board.rooms().get(roomIndex).slots().get(index);
    }

    // ====================================================================

    @Test
    @DisplayName("基本结构：每间房 56 格，时间刻度 08:00–22:00")
    void boardShape() {
        RoomBoardService.Board board = service.build(TODAY.plusDays(1), ME);

        assertEquals(56, board.slotsPerDay());
        assertEquals(2, board.rooms().size());
        assertEquals(56, board.rooms().get(0).slots().size());
        assertEquals("08:00", board.openTime());
        assertEquals("22:00", board.closeTime());
        assertEquals(15, board.unitMinutes());
        assertEquals(15, board.hourMarks().size(), "08:00 到 22:00 共 15 个整点刻度");
        assertEquals("08:00", board.hourMarks().get(0));
        assertEquals("22:00", board.hourMarks().get(14));
        assertEquals("08:15", slotAt(board, 0, 1).label());
        assertNull(board.warning());
    }

    @Test
    @DisplayName("23:45 关门的排期有限返回，最后一个刻度是关门时刻")
    void lateClosingHourMarksDoNotWrap() {
        RoomBoardService lateBoard = serviceWithSchema(SlotSchema.of(8 * 60, 23 * 60 + 45, 15, 1, 16, 7));

        RoomBoardService.Board board = assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> lateBoard.build(TODAY.plusDays(1), ME));

        assertEquals(63, board.slotsPerDay());
        assertEquals(17, board.hourMarks().size());
        assertEquals(List.of("22:00", "23:00", "23:45"), board.hourMarks().subList(14, 17));
        assertEquals("23:30", slotAt(board, 0, 62).label());
    }

    @Test
    @DisplayName("非整点开放且单元为 45 分钟时，标题刻度仍落在实际格子上")
    void hourMarksFollowActualGridBoundaries() {
        RoomBoardService customBoard = serviceWithSchema(SlotSchema.of(8 * 60 + 15, 12 * 60, 45, 1, 16, 7));

        RoomBoardService.Board board = customBoard.build(TODAY.plusDays(1), ME);

        assertEquals(List.of("08:15", "09:45", "10:30", "11:15", "12:00"), board.hourMarks());
        assertEquals(List.of("08:15", "09:00", "09:45", "10:30", "11:15"),
                board.rooms().get(0).slots().stream().map(RoomBoardService.Slot::label).toList());
    }

    @Test
    @DisplayName("旧待审无法映射到新网格时提示并保留当天其他时段")
    void incompatiblePendingTimesDoNotBreakTheBoard() {
        LocalDate day = TODAY.plusDays(1);
        RoomBoardService customBoard = serviceWithSchema(SlotSchema.of(8 * 60, 22 * 60, 30, 1, 16, 7));
        roomB.setRoomStatus(0);
        int pending = ReservationStatus.PENDING.code();
        Reservation oldPending = reservation(301L, ME, pending, day.atTime(8, 15), day.atTime(8, 45));
        when(reservationMapper.findActiveOnDate(any(), any())).thenReturn(List.of(
                oldPending,
                reservation(302L, ME, pending, day.atTime(8, 30), day.atTime(9, 15)),
                reservation(303L, ME, pending, day.atTime(7, 30), day.atTime(8, 0)),
                reservation(304L, ME, pending, day.atTime(21, 30), day.atTime(22, 30)),
                reservation(305L, ME, pending, day.atTime(9, 30), day.atTime(9, 45)),
                reservation(306L, ME, pending, day.atTime(10, 0), day.atTime(11, 0))));

        RoomBoardService.Board board = customBoard.build(day, ME);

        assertTrue(board.warning().contains("5 笔待审申请的时间与当前排期设置不一致"));
        assertEquals("FREE", slotAt(board, 0, 0).state());
        assertEquals("FREE", slotAt(board, 0, 1).state());
        assertEquals("FREE", slotAt(board, 0, 27).state());
        assertEquals("MINE_PENDING", slotAt(board, 0, 4).state());
        assertEquals("MINE_PENDING", slotAt(board, 0, 5).state());
        assertTrue(slotAt(board, 1, 0).actionable());
        assertEquals(day.atTime(8, 15), oldPending.getStartTime());
        assertEquals(day.atTime(8, 45), oldPending.getEndTime());
        assertEquals(pending, oldPending.getReservationStatus());
        assertEquals("09:00", board.hourMarks().get(1));
        assertEquals(board.hourMarks().get(1), slotAt(board, 0, 2).label());
    }

    @Test
    @DisplayName("约束快照：低信用标记 blocked 并要求用途，高信用放开")
    void limitsFollowCreditBands() {
        // 默认 mock 返回 0 分：低于准入线，应标记不可预约
        RoomBoardService.Board low = service.build(TODAY.plusDays(1), ME);
        assertTrue(low.limits().blocked(), "0 分低于准入线，必须标记不可预约");
        assertTrue(low.limits().requirePurpose(), "低于中间档必须要求填用途");
        assertTrue(low.limits().blockReason() != null && !low.limits().blockReason().isBlank(),
                "阻断必须给出可读原因，不能只留一个 true");

        when(creditService.scoreOf(ME)).thenReturn(95);
        RoomBoardService.Board high = service.build(TODAY.plusDays(1), ME);
        assertFalse(high.limits().blocked());
        assertFalse(high.limits().requirePurpose(), "信用高于中间档不强制用途");
        assertEquals(Integer.valueOf(95), high.limits().creditScore());
    }

    @Test
    void activeViolationBlocksStudentsAndLeavesPrivilegedRolesOnDirectBooking() {
        when(creditService.scoreOf(ME)).thenReturn(95);
        when(reservationMapper.countActiveViolation(ME)).thenReturn(1);
        LocalDate tomorrow = TODAY.plusDays(1);

        var limits = service.build(tomorrow, ME, "STUDENT").limits();
        assertTrue(limits.blocked());
        assertTrue(limits.blockReason().contains("未处理的违规记录"));
        assertNull(service.build(tomorrow, ME, "TEACHER").limits());
        assertNull(service.build(tomorrow, ME, "ADMIN").limits());
    }

    @Test
    @DisplayName("区分我的/别人的占用与待审批")
    void distinguishesMineAndOthers() {
        // 明天 10:00 起：我的一笔已通过（index 8），别人一笔已通过（index 9）
        when(reservationSlotMapper.findByDate(TODAY.plusDays(1))).thenReturn(List.of(
                slot(100L, 8), slot(101L, 9)));
        when(reservationMapper.findActiveOnDate(any(), any())).thenReturn(List.of(
                reservation(100L, ME, ReservationStatus.APPROVED.code(),
                        TODAY.plusDays(1).atTime(10, 0), TODAY.plusDays(1).atTime(10, 15)),
                reservation(101L, 8L, ReservationStatus.APPROVED.code(),
                        TODAY.plusDays(1).atTime(10, 15), TODAY.plusDays(1).atTime(10, 30)),
                // 我的待审批盖住 index 10
                reservation(102L, ME, ReservationStatus.PENDING.code(),
                        TODAY.plusDays(1).atTime(10, 30), TODAY.plusDays(1).atTime(10, 45)),
                // 别人的待审批盖住 index 11
                reservation(103L, 9L, ReservationStatus.PENDING.code(),
                        TODAY.plusDays(1).atTime(10, 45), TODAY.plusDays(1).atTime(11, 0))
        ));

        RoomBoardService.Board board = service.build(TODAY.plusDays(1), ME);

        assertEquals("MINE", slotAt(board, 0, 8).state());
        assertFalse(slotAt(board, 0, 8).actionable(), "自己的预约不能再点");

        assertEquals("OCCUPIED", slotAt(board, 0, 9).state());
        assertFalse(slotAt(board, 0, 9).actionable());

        assertEquals("MINE_PENDING", slotAt(board, 0, 10).state());
        assertTrue(slotAt(board, 0, 10).actionable(), "待审批不占单元，仍可选");

        assertEquals("PENDING_ONLY", slotAt(board, 0, 11).state());
        assertTrue(slotAt(board, 0, 11).actionable(), "别人待审批不阻止我再申请");

        assertEquals("FREE", slotAt(board, 0, 12).state());
        assertTrue(slotAt(board, 0, 12).actionable());
    }

    @Test
    @DisplayName("维护中的房间整行不可选")
    void closedRoomIsNotSelectable() {
        RoomBoardService.Board board = service.build(TODAY.plusDays(1), ME);

        RoomBoardService.RoomRow rowB = board.rooms().get(1);
        assertEquals(2L, rowB.roomId());
        for (int i = 0; i < rowB.slots().size(); i++) {
            assertEquals("CLOSED", rowB.slots().get(i).state(), "第 " + i + " 格应为维护中");
            assertFalse(rowB.slots().get(i).actionable());
        }
    }

    @Test
    @DisplayName("今天的已过去单元不可选，正在进行的仍可选")
    void pastSlotsToday() {
        RoomBoardService.Board board = service.build(TODAY, ME);

        // 08:00–08:15 已结束
        assertEquals("PAST", slotAt(board, 0, 0).state());
        assertFalse(slotAt(board, 0, 0).actionable());
        // 08:45–09:00 恰好结束于当前时刻
        assertEquals("PAST", slotAt(board, 0, 3).state());
        // 09:00–09:15 正在进行（结束时刻 > now）
        assertEquals("FREE", slotAt(board, 0, 4).state());
        assertTrue(slotAt(board, 0, 4).actionable());
    }

    @Test
    @DisplayName("BUG-010 10:01 时 10:00 那格必须不可选（与后端 start<now 拒绝保持一致）")
    void startedSlotIsNotActionable() {
        MutableClock late = MutableClock.at(TODAY.atTime(10, 1));
        RoomBoardService lateService = new RoomBoardService(meetingRoomMapper, reservationMapper,
                reservationSlotMapper, schema, late, RuleParamsProvider.defaults(), creditService, userMapper, mock(RoomMaintenanceMapper.class));

        RoomBoardService.Board board = lateService.build(TODAY, ME);

        // 10:00–10:15 已经开始了 1 分钟：后端会拒绝 start<now，界面不能再标成可选
        assertEquals("PAST", slotAt(board, 0, 8).state());
        assertFalse(slotAt(board, 0, 8).actionable(), "已开始的格子不能可选");
        // 10:15–10:30 尚未开始
        assertEquals("FREE", slotAt(board, 0, 9).state());
        assertTrue(slotAt(board, 0, 9).actionable());
    }

    @Test
    @DisplayName("开始时刻恰好等于 now 时仍可选（后端允许 start == now，界面不能提前禁用）")
    void exactStartIsStillActionable() {
        MutableClock exact = MutableClock.at(TODAY.atTime(10, 0));
        RoomBoardService exactService = new RoomBoardService(meetingRoomMapper, reservationMapper,
                reservationSlotMapper, schema, exact, RuleParamsProvider.defaults(), creditService, userMapper, mock(RoomMaintenanceMapper.class));

        RoomBoardService.Board board = exactService.build(TODAY, ME);

        assertEquals("FREE", slotAt(board, 0, 8).state());
        assertTrue(slotAt(board, 0, 8).actionable());
    }

    @Test
    @DisplayName("超出可预约天数：整板不可约，但仍返回数据供查看")
    void tooFarAhead() {
        LocalDate far = TODAY.plusDays(8);

        RoomBoardService.Board board = service.build(far, ME);

        assertFalse(board.bookable());
        assertEquals("TOO_FAR", slotAt(board, 0, 8).state());
        assertFalse(slotAt(board, 0, 8).actionable());
        assertEquals(56, board.rooms().get(0).slots().size(), "超期也要能看，不能空白页");
    }

    @Test
    @DisplayName("未登录（userId 为空）时别人的占用不会被误判成我的")
    void anonymousSeesOthersAsOccupied() {
        when(reservationSlotMapper.findByDate(TODAY.plusDays(1))).thenReturn(List.of(slot(100L, 8)));
        when(reservationMapper.findActiveOnDate(any(), any())).thenReturn(List.of(
                reservation(100L, ME, ReservationStatus.APPROVED.code(),
                        TODAY.plusDays(1).atTime(10, 0), TODAY.plusDays(1).atTime(10, 15))));

        RoomBoardService.Board board = service.build(TODAY.plusDays(1), null);

        assertEquals("OCCUPIED", slotAt(board, 0, 8).state());
    }

    @Test
    @DisplayName("当天的待审批也按单元展开，跨多个单元都要标出来")
    void pendingSpansMultipleUnits() {
        when(reservationMapper.findActiveOnDate(any(), any())).thenReturn(List.of(
                reservation(200L, ME, ReservationStatus.PENDING.code(),
                        TODAY.plusDays(1).atTime(14, 0), TODAY.plusDays(1).atTime(14, 45))));

        RoomBoardService.Board board = service.build(TODAY.plusDays(1), ME);

        for (int i = 24; i <= 26; i++) {
            assertEquals("MINE_PENDING", slotAt(board, 0, i).state(),
                    "14:00–14:45 应覆盖第 " + i + " 格");
        }
        assertEquals("FREE", slotAt(board, 0, 27).state());
    }
}
