package com.wyc.demo03.service;

import com.wyc.demo03.common.RoleConstant;
import com.wyc.demo03.domain.ReservationStatus;
import com.wyc.demo03.domain.ReservationPolicy;
import com.wyc.demo03.entity.RoomMaintenance;
import com.wyc.demo03.mapper.RoomMaintenanceMapper;
import com.wyc.demo03.domain.RuleParams;
import com.wyc.demo03.domain.SlotSchema;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.entity.ReservationSlot;
import com.wyc.demo03.entity.User;
import com.wyc.demo03.mapper.UserMapper;
import com.wyc.demo03.mapper.MeetingRoomMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.mapper.ReservationSlotMapper;
import com.wyc.demo03.rule.RuleParamsProvider;
import com.wyc.demo03.rule.basic.NoActiveViolationRule;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 排期板聚合（计划 7.2 / P6-T01）。
 *
 * <p>一次请求返回"某一天所有房间 × 所有单元"的状态，前端只负责渲染，不再逐房间轮询。
 * 这样 2 个房间 112 格只需要一次查询，且各格状态在同一时刻快照下计算，不会出现
 * "左边房间显示空闲、右边显示占用"这种自相矛盾的画面。
 *
 * <h3>状态优先级（从高到低）</h3>
 * <pre>
 * CLOSED       房间维护中 —— 整行都不可选
 * PAST         该格的结束时刻已过 —— 不可选
 * MINE         我的有效预约占着
 * OCCUPIED     别人的有效预约占着
 * MINE_PENDING 我的待审批盖着（可以再约，但要提示）
 * PENDING_ONLY 别人的待审批盖着（可以约，但要提示可能被拒）
 * TOO_FAR      超出可提前预约天数
 * FREE         可选
 * </pre>
 */
@Service
@RequiredArgsConstructor
public class RoomBoardService {

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    /** 单元状态。前端按这个字符串选样式，不要在前后端各维护一套枚举。 */
    public enum SlotState {
        FREE, OCCUPIED, PENDING_ONLY, MINE, MINE_PENDING, PAST, CLOSED, TOO_FAR
    }

    public record Slot(int index, String label, String state, boolean actionable, String hint) {
    }

    public record RoomRow(Long roomId, String roomName, Integer capacity, int roomStatus,
                          List<Slot> slots) {
    }

    /**
     * 当前用户的约束快照。
     *
     * <p>给前端「提前告知」用，**不是规则的副本**：判定仍只发生在
     * {@code RuleEngine}，这里只是把已经算好的阈值和结论透出去。
     * 前端据此在点选阶段提示，避免用户填完才被打回。
     *
     * @param blocked 信用分低于准入线，提交必被拒
     */
    public record Limits(Integer creditScore, int purposeMinCredit, boolean requirePurpose,
                         int maxContinuousMinutes, int manualReviewHeadcount,
                         int autoApproveCredit, int midCreditMin, int midMaxDurationMinutes,
                         Integer dailyLimit, Integer usedToday,
                         boolean blocked, String blockReason) {
    }

    public record Board(String date, String openTime, String closeTime, int unitMinutes,
                        int slotsPerDay, boolean bookable, List<String> hourMarks,
                        List<RoomRow> rooms, Limits limits, String warning, Integer teacherOverrideHours) {
    }

    private final MeetingRoomMapper meetingRoomMapper;
    private final ReservationMapper reservationMapper;
    private final ReservationSlotMapper reservationSlotMapper;
    private final SlotSchema slotSchema;
    private final Clock clock;
    private final RuleParamsProvider ruleParamsProvider;
    private final CreditService creditService;
    private final UserMapper userMapper;
    private final RoomMaintenanceMapper roomMaintenanceMapper;

    /**
     * 构建某日的排期板。
     *
     * @param date 日期；null 表示今天
     * @param userId 当前用户，用于区分"我的"与"别人的"
     */
    public Board build(LocalDate date, Long userId) {
        return build(date, userId, null);
    }

    /**
     * @param role 当前用户角色。教师对「别人已占用但尚未开始」的格子可覆盖，
     *             这个判断只有后端有（前端拿不到别人的预约状态），所以必须在这里算。
     */
    public Board build(LocalDate date, Long userId, String role) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate day = date == null ? now.toLocalDate() : date;

        boolean tooFar = day.isAfter(now.toLocalDate().plusDays(slotSchema.maxAdvanceDays()));
        boolean bookable = !tooFar;

        // 1) 有效占用：roomId → (index → reservationId)
        Map<Long, Map<Integer, Long>> occupied = new HashMap<>();
        for (ReservationSlot slot : reservationSlotMapper.findByDate(day)) {
            occupied.computeIfAbsent(slot.getRoomId(), k -> new HashMap<>())
                    .put(slot.getSlotIndex(), slot.getReservationId());
        }

        // 2) 当天进行中的预约（含待审批），用于区分我的/别人的
        List<Reservation> active = reservationMapper.findActiveOnDate(
                day.atStartOfDay(), day.plusDays(1).atStartOfDay());
        Map<Long, Reservation> byId = new HashMap<>();
        Map<Long, Set<Integer>> minePending = new HashMap<>();
        Map<Long, Set<Integer>> othersPending = new HashMap<>();
        int unalignedPendingCount = 0;
        for (Reservation r : active) {
            byId.put(r.getId(), r);
            ReservationStatus status = r.statusOrNull();
            if (status != ReservationStatus.PENDING) {
                continue;
            }
            LocalDateTime start = r.getStartTime();
            LocalDateTime end = r.getEndTime();
            int from = slotSchema.indexOf(start);
            int to = slotSchema.indexOf(end);
            // 排期只校验能否显示，历史申请的原始起止不变。
            if (from < 0 || to <= from || !day.equals(start.toLocalDate()) || !day.equals(end.toLocalDate())) {
                unalignedPendingCount++;
                continue;
            }
            boolean mine = userId != null && userId.equals(r.getUserId());
            Map<Long, Set<Integer>> target = mine ? minePending : othersPending;
            Set<Integer> pendingSlots = target.computeIfAbsent(r.getRoomId(), k -> new HashSet<>());
            for (int i = from; i < to; i++) {
                pendingSlots.add(i);
            }
        }

        boolean direct = ReservationPolicy.booksDirectly(role);
        boolean teacher = RoleConstant.TEACHER.equals(role);
        int leadHours = teacher ? ruleParamsProvider.current().teacherOverrideHours() : 0;
        Set<Long> overridableOwners = new HashSet<>();
        if (direct) {
            List<Long> owners = active.stream().filter(Reservation::occupiesSlot)
                    .map(Reservation::getUserId).distinct().toList();
            if (!owners.isEmpty()) {
                for (User user : userMapper.selectByIds(owners)) {
                    if (ReservationPolicy.canOverrideRole(role, user.getRole())) {
                        overridableOwners.add(user.getId());
                    }
                }
            }
        }

        // 3) 逐房间逐格判定
        // 复制一份再排序：无论 mapper 返回的是可变 List 还是不可变 List，都不能原地改别人的集合
        List<MeetingRoom> rooms = new ArrayList<>(meetingRoomMapper.selectList(null));
        rooms.sort(Comparator.comparing(MeetingRoom::getId));

        Map<Long, List<RoomMaintenance>> maintenanceByRoom = new HashMap<>();
        for (RoomMaintenance window : roomMaintenanceMapper.findOverlappingOnDate(
                day.atStartOfDay(), day.plusDays(1).atStartOfDay())) {
            maintenanceByRoom.computeIfAbsent(window.getRoomId(), ignored -> new ArrayList<>()).add(window);
        }
        List<RoomRow> rows = new ArrayList<>(rooms.size());
        for (MeetingRoom room : rooms) {
            boolean closed = Integer.valueOf(1).equals(room.getRoomStatus());
            List<RoomMaintenance> maintained = maintenanceByRoom.getOrDefault(room.getId(), List.of());
            Map<Integer, Long> roomOccupied = occupied.getOrDefault(room.getId(), Map.of());
            Set<Integer> roomMinePending = minePending.getOrDefault(room.getId(), Set.of());
            Set<Integer> roomOthersPending = othersPending.getOrDefault(room.getId(), Set.of());

            List<Slot> slots = new ArrayList<>(slotSchema.slotsPerDay());
            for (int i = 0; i < slotSchema.slotsPerDay(); i++) {
                LocalDateTime start = slotSchema.startOf(day, i);
                LocalDateTime end = start.plusMinutes(slotSchema.unitMinutes());
                boolean planned = maintained.stream().anyMatch(window ->
                        window.getStartTime().isBefore(end) && window.getEndTime().isAfter(start));
                slots.add(judge(i, start, now, closed ? "房间维护中" : planned ? "计划维护" : null,
                        tooFar, userId, teacher, leadHours, overridableOwners,
                        roomOccupied, byId, roomMinePending, roomOthersPending));
            }
            rows.add(new RoomRow(room.getId(), room.getRoomName(), room.getCapacity(),
                    room.getRoomStatus() == null ? 0 : room.getRoomStatus(), slots));
        }

        String warning = unalignedPendingCount == 0 ? null
                : "当天有 %d 笔待审申请的时间与当前排期设置不一致，暂无法标在网格上。申请仍保留，可在「我的预约」查看自己的申请。"
                        .formatted(unalignedPendingCount);
        return new Board(day.toString(), slotSchema.openLabel(), slotSchema.closeLabel(),
                slotSchema.unitMinutes(), slotSchema.slotsPerDay(), bookable,
                hourMarks(day), rows, direct ? null : buildLimits(userId), warning, teacher ? leadHours : null);
    }

    /**
     * 当前用户约束快照。用户为空时只给默认阈值，不查信用分。
     *
     * <p>区分两种"不满足"：{@code blocked} 表示当前未满足信用或违规准入条件，
     * 其余阈值（连续时长、人数）只是**转人工**，前端提示口径不能混。
     */
    private Limits buildLimits(Long userId) {
        RuleParams p = ruleParamsProvider.current();
        if (userId == null) {
            return new Limits(null, p.midCreditMin(), false, p.maxContinuousMinutes(),
                    p.manualReviewHeadcount(), p.autoApproveCredit(), p.midCreditMin(),
                    p.midMaxDurationMinutes(), p.autoApproveDailyLimit(), null, false, null);
        }
        LocalDate today = LocalDate.now(clock);
        int credit = creditService.scoreOf(userId);
        String reason = null;
        if (credit < p.baseRuleMinCredit()) {
            reason = "信用分 " + credit + " 分，低于准入线 " + p.baseRuleMinCredit() + " 分，暂时无法预约";
        } else if (reservationMapper.countActiveViolation(userId) > 0) {
            reason = NoActiveViolationRule.REJECTION_MESSAGE;
        }
        return new Limits(credit, p.midCreditMin(), credit < p.midCreditMin(),
                p.maxContinuousMinutes(), p.manualReviewHeadcount(), p.autoApproveCredit(),
                p.midCreditMin(), p.midMaxDurationMinutes(), p.autoApproveDailyLimit(),
                // "今日已用"按提交日算，与 RuleEngine 的口径保持一致
                reservationMapper.countAutoPassOnDate(userId,
                        today.atStartOfDay(), today.plusDays(1).atStartOfDay()),
                reason != null, reason);
    }

    // ====================================================================

    private Slot judge(int index, LocalDateTime start, LocalDateTime now,
                       String closure, boolean tooFar, Long userId, boolean teacher, int leadHours,
                       Set<Long> overridableOwners,
                       Map<Integer, Long> occupied, Map<Long, Reservation> byId,
                       Set<Integer> minePending, Set<Integer> othersPending) {
        String label = start.toLocalTime().format(HH_MM);

        if (closure != null) {
            return new Slot(index, label, SlotState.CLOSED.name(), false, closure);
        }
        // 可选性必须与后端提交校验同一契约：SlotSchema 拒绝 start < now。
        // 因此这里用**开始时刻**判断，而不是结束时刻 —— 否则 10:01 时 10:00–10:15 会显示可选，
        // 用户点了却收到"不能预约过去的时间"。开始时刻恰好等于 now 时后端允许，这里也保持可选。
        if (start.isBefore(now)) {
            return new Slot(index, label, SlotState.PAST.name(), false,
                    "该时段已开始，无法预约");
        }
        Long reservationId = occupied.get(index);
        if (reservationId != null) {
            Reservation r = byId.get(reservationId);
            boolean mine = userId != null && r != null && userId.equals(r.getUserId());
            if (mine) {
                return new Slot(index, label, SlotState.MINE.name(), false, "我的预约");
            }
            if (!tooFar && r != null && overridableOwners.contains(r.getUserId())) {
                if (ReservationPolicy.canOverrideTime(r, now, leadHours)) {
                    return new Slot(index, label, SlotState.OCCUPIED.name(), true,
                            "该时段已有预约，覆盖将取消对方整笔预约");
                }
                if (teacher && r.statusOrNull() == ReservationStatus.APPROVED && !r.hasStarted(now)) {
                    return new Slot(index, label, SlotState.OCCUPIED.name(), false, "已过教师覆盖截止时间");
                }
            }
            return new Slot(index, label, SlotState.OCCUPIED.name(), false, null);
        }
        if (minePending.contains(index)) {
            return new Slot(index, label, SlotState.MINE_PENDING.name(), true, "我的申请待审批");
        }
        if (othersPending.contains(index)) {
            return new Slot(index, label, SlotState.PENDING_ONLY.name(), true, "有人正在申请");
        }
        if (tooFar) {
            return new Slot(index, label, SlotState.TOO_FAR.name(), false, "超出可预约天数");
        }
        return new Slot(index, label, SlotState.FREE.name(), true, null);
    }

    /** 从开放时刻起，每个小时范围内有格子时，标出第一格的实际开始时间。 */
    private List<String> hourMarks(LocalDate day) {
        List<String> marks = new ArrayList<>();
        int lastHour = -1;
        for (int index = 0; index < slotSchema.slotsPerDay(); index++) {
            int elapsedHours = index * slotSchema.unitMinutes() / 60;
            if (elapsedHours != lastHour) {
                marks.add(slotSchema.startOf(day, index).format(HH_MM));
                lastHour = elapsedHours;
            }
        }
        marks.add(slotSchema.closeLabel());
        return marks;
    }
}
