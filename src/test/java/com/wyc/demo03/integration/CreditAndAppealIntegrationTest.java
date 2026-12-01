package com.wyc.demo03.integration;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wyc.demo03.domain.ReservationStatus;
import com.wyc.demo03.domain.RuleParams;
import com.wyc.demo03.entity.Appeal;
import com.wyc.demo03.entity.CreditLog;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.entity.ReservationSlot;
import com.wyc.demo03.entity.RoomMaintenance;
import com.wyc.demo03.entity.User;
import com.wyc.demo03.mapper.AppealMapper;
import com.wyc.demo03.mapper.CreditAccountMapper;
import com.wyc.demo03.mapper.CreditLogMapper;
import com.wyc.demo03.mapper.MeetingRoomMapper;
import com.wyc.demo03.mapper.ReservationMapper;
import com.wyc.demo03.mapper.ReservationSlotMapper;
import com.wyc.demo03.mapper.RoomMaintenanceMapper;
import com.wyc.demo03.service.AppealService;
import com.wyc.demo03.service.CreditService;
import com.wyc.demo03.service.NotificationService;
import com.wyc.demo03.service.ReservationService;
import com.wyc.demo03.service.RuleConfigService;
import com.wyc.demo03.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 信用账本与申诉的真库集成测试。
 *
 * <p>单测能证明逻辑分支，证明不了"唯一键真的挡住了重复扣分""申诉对冲后分数回到原值"。
 * 这两件事直接决定用户会不会被冤枉扣两次分，必须在真库上验。
 */
@org.springframework.test.context.ActiveProfiles({"local", "test"})
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CreditAndAppealIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private Clock clock;
    @Autowired private ReservationService reservationService;
    @Autowired private CreditService creditService;
    @Autowired private NotificationService notifications;
    @Autowired private AppealService appealService;
    @Autowired private AppealMapper appealMapper;
    @Autowired private RuleConfigService ruleConfigService;
    @Autowired private ReservationMapper reservationMapper;
    @Autowired private CreditLogMapper creditLogMapper;
    @Autowired private CreditAccountMapper creditAccountMapper;
    @Autowired private ReservationSlotMapper slotMapper;
    @Autowired private MeetingRoomMapper roomMapper;
    @Autowired private RoomMaintenanceMapper maintenanceMapper;
    @Autowired private UserService userService;

    private User student;
    private Long adminId;

    @BeforeEach
    void setUp() {
        student = userService.lambdaQuery().eq(User::getUsername, "student01").one();
        adminId = userService.lambdaQuery().eq(User::getUsername, "admin01").one().getId();
        assertNotNull(student);

        // 清掉该用户的历史信用流水并复位分数，保证断言的是"本次操作的效果"
        creditLogMapper.delete(new LambdaQueryWrapper<CreditLog>()
                .eq(CreditLog::getUserId, student.getId()));
        var account = creditAccountMapper.selectById(student.getId());
        if (account != null) {
            account.setScore(100);
            account.setUpdatedAt(LocalDateTime.now());
            creditAccountMapper.updateById(account);
        }
    }

    /** 直接插一笔已通过、且开始时刻在过去（已过签到截止）的预约。 */
    private Reservation insertOverdue() {
        Reservation r = new Reservation();
        r.setUserId(student.getId());
        r.setRoomId(1L);
        LocalDateTime start = LocalDateTime.now().minusMinutes(30).withSecond(0).withNano(0);
        r.setStartTime(start);
        r.setEndTime(start.plusMinutes(45));
        r.setAttendeeCount(2);
        r.setReservationStatus(ReservationStatus.APPROVED.code());
        reservationMapper.insert(r);
        return r;
    }

    private MockHttpSession browserSession(User user) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("Id", user.getId());
        session.setAttribute("username", user.getUsername());
        session.setAttribute("name", user.getName());
        session.setAttribute("role", user.getRole());
        session.setAttribute("_csrf", "test-token");
        return session;
    }

    private int score() {
        return creditService.scoreOf(student.getId());
    }

    private long countLogs(CreditLog.Reason reason) {
        return creditLogMapper.selectCount(new LambdaQueryWrapper<CreditLog>()
                .eq(CreditLog::getUserId, student.getId())
                .eq(CreditLog::getReasonCode, reason.name()));
    }

    // ====================================================================

    @Test
    @DisplayName("重复扫描同一笔爽约，只扣分和发通知一次")
    void noShowDeductsAndNotifiesOnlyOnce() {
        insertOverdue();

        reservationService.releaseNoShow(LocalDateTime.now());
        reservationService.releaseNoShow(LocalDateTime.now());

        assertEquals(1, countLogs(CreditLog.Reason.NO_SHOW), "同一次爽约只能有一条流水");
        assertEquals(90, score());
        var notices = notifications.unread(student.getId()).stream()
                .filter(n -> n.title().equals("预约已超时释放")).toList();
        assertEquals(1, notices.size());
        assertTrue(notices.get(0).message().contains("签到截止仍未签到"));
        assertEquals("/my-reservations?status=2", notices.get(0).destination());
    }

    @Test
    @DisplayName("已签到并正常结束加 2 分（分数上限 100，所以看流水更可靠）")
    void onTimeFinishAwardsTwoPoints() {
        Reservation r = insertOverdue();
        r.setReservationStatus(ReservationStatus.CHECKED_IN.code());
        r.setEndTime(LocalDateTime.now().minusMinutes(1));
        reservationMapper.updateById(r);

        reservationService.finishExpired(LocalDateTime.now());

        assertEquals(1, countLogs(CreditLog.Reason.ON_TIME_CHECKIN));
        CreditLog award = creditLogMapper.selectList(new LambdaQueryWrapper<CreditLog>()
                .eq(CreditLog::getUserId, student.getId())
                .eq(CreditLog::getReasonCode, CreditLog.Reason.ON_TIME_CHECKIN.name())).get(0);
        assertEquals(2, award.getDelta());
    }

    @Test
    @DisplayName("30 日内再犯加倍：第二条爽约扣 20 分")
    void repeatNoShowDoubles() {
        insertOverdue();
        reservationService.releaseNoShow(LocalDateTime.now());
        assertEquals(90, score());

        insertOverdue();
        reservationService.releaseNoShow(LocalDateTime.now());

        assertEquals(2, countLogs(CreditLog.Reason.NO_SHOW));
        assertEquals(1, countLogs(CreditLog.Reason.REPEAT_DOUBLE), "必须留下加倍说明");
        assertEquals(70, score(), "第二次应扣 20（−10 加倍）");
    }

    @Test
    @DisplayName("信用页提交扣分申诉，复核成立后只撤销该笔扣分及违规限制")
    void appealRevokeRestoresScore() throws Exception {
        Reservation reservation = insertOverdue();
        reservationService.releaseNoShow(LocalDateTime.now());
        Reservation usedReservation = insertOverdue();
        usedReservation.setReservationStatus(ReservationStatus.FINISHED.code());
        reservationMapper.updateById(usedReservation);
        MockHttpSession studentSession = browserSession(student);
        var nextStart = LocalDateTime.now(clock).toLocalDate().plusDays(1).atTime(14, 0);
        String date = nextStart.toLocalDate().toString();
        mvc.perform(get("/api/room-board").session(studentSession).param("date", date))
                .andExpect(jsonPath("$.data.limits.blocked").value(false));

        reservationService.markViolation(usedReservation.getId(), adminId, "待核实的违规认定");
        assertEquals(70, score());
        assertEquals(1, reservationMapper.countActiveViolation(student.getId()));
        mvc.perform(post("/api/reservation/apply").session(studentSession).param("_csrf", "test-token")
                        .param("roomId", "1").param("attendeeCount", "2")
                        .param("startTime", nextStart.toString()).param("endTime", nextStart.plusMinutes(30).toString()))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message", containsString("未处理的违规记录")));
        mvc.perform(get("/api/room-board").session(studentSession).param("date", date))
                .andExpect(jsonPath("$.data.limits.blocked").value(true))
                .andExpect(jsonPath("$.data.limits.blockReason", containsString("未处理的违规记录")));

        CreditLog deduction = creditLogMapper.selectOne(new LambdaQueryWrapper<CreditLog>()
                .eq(CreditLog::getUserId, student.getId())
                .eq(CreditLog::getReasonCode, CreditLog.Reason.VIOLATION.name()));
        String formPath = "/appeal/new?type=CREDIT&targetId=" + deduction.getId();
        String formLink = formPath.replace("&", "&amp;") + "\"";
        mvc.perform(get("/credit").session(studentSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(formLink)));
        mvc.perform(get(formPath).session(studentSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"targetId\" value=\"" + deduction.getId() + "\"")));
        mvc.perform(post("/appeal/submit").session(studentSession).param("_csrf", "test-token")
                        .param("type", "CREDIT").param("targetId", deduction.getId().toString())
                        .param("reason", "违规认定有误").param("evidence", "现场记录 <附件>"))
                .andExpect(redirectedUrl("/appeal"));

        Appeal appeal = appealMapper.selectOne(new LambdaQueryWrapper<Appeal>()
                .eq(Appeal::getUserId, student.getId())
                .eq(Appeal::getTargetType, Appeal.TargetType.CREDIT.name())
                .eq(Appeal::getTargetId, deduction.getId()));
        assertNotNull(appeal);
        User reviewer = userService.lambdaQuery().eq(User::getUsername, "admin02").one();
        MockHttpSession reviewerSession = browserSession(reviewer);
        mvc.perform(get("/appeal/review").session(reviewerSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("现场记录 &lt;附件&gt;")));
        mvc.perform(post("/appeal/decide").session(reviewerSession).param("_csrf", "test-token")
                        .param("id", appeal.getId().toString()).param("status", "REVOKED")
                        .param("note", "核实属实，撤销违规扣分"))
                .andExpect(redirectedUrl("/appeal/review"));
        mvc.perform(get("/credit").session(studentSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/appeal#appeal-" + appeal.getId() + "\"")))
                .andExpect(content().string(containsString("扣分已撤销")));

        assertEquals(90, score(), "只撤销违规扣分，保留未申诉的爽约扣分");
        assertEquals(0, reservationMapper.countActiveViolation(student.getId()));
        assertEquals(1, countLogs(CreditLog.Reason.APPEAL_REVOKE));
        mvc.perform(get("/api/room-board").session(studentSession).param("date", date))
                .andExpect(jsonPath("$.data.limits.blocked").value(false));

        // ★ 关键：申诉成立只撤销扣分，绝不恢复时段。
        //   时段早就可能被别人订走了，恢复等于制造重叠占用。
        assertEquals(0, slotMapper.findByReservationId(reservation.getId()).size(),
                "申诉成立不能恢复占用单元");
        assertEquals(ReservationStatus.TIMEOUT_RELEASED.code(),
                reservationMapper.selectById(reservation.getId()).getReservationStatus(),
                "预约状态也不该被申诉改回来");
    }

    @Test
    @DisplayName("同一项扣分只能申诉一次")
    void appealIsOneShot() {
        insertOverdue();
        reservationService.releaseNoShow(LocalDateTime.now());
        CreditLog deduction = creditLogMapper.selectList(new LambdaQueryWrapper<CreditLog>()
                .eq(CreditLog::getUserId, student.getId())
                .eq(CreditLog::getReasonCode, CreditLog.Reason.NO_SHOW.name())).get(0);

        appealService.submit(student.getId(), Appeal.TargetType.CREDIT, deduction.getId(), "第一次", null);

        assertThrows(IllegalArgumentException.class, () -> appealService.submit(
                student.getId(), Appeal.TargetType.CREDIT, deduction.getId(), "第二次", null));
    }

    @Test
    @DisplayName("申诉复核可读展示教师覆盖，替代时段排除实际占用、索引冲突与维护")
    void replacementAvailabilityUsesRealOccupancy() throws Exception {
        MeetingRoom room = new MeetingRoom();
        room.setRoomName("复核测试室");
        room.setCapacity(8);
        room.setRoomStatus(0);
        roomMapper.insert(room);
        var day = LocalDateTime.now(clock).toLocalDate().plusDays(1);
        Long roomId = room.getId();
        Reservation original = insertReservation(roomId, day.atTime(9, 0), day.atTime(9, 30), ReservationStatus.CANCELED);
        original.setCancelSource("TEACHER_OVERRIDE");
        original.setDecisionReason("被教师的预约覆盖，请重新选择时段");
        reservationMapper.updateById(original);
        Appeal appeal = appealService.submit(student.getId(), Appeal.TargetType.RESERVATION,
                original.getId(), "原房间是我先订的", null);
        String decision = "教师预约了同一房间的重叠时段，系统取消了这笔预约。";

        Reservation occupying = insertReservation(roomId, day.atTime(9, 5), day.atTime(9, 35), ReservationStatus.APPROVED);
        slotMapper.insert(ReservationSlot.of(occupying.getId(), roomId, day, 12)); // 11:00 的旧索引
        insertReservation(roomId, day.atTime(12, 0), day.atTime(12, 30), ReservationStatus.PENDING);
        RoomMaintenance maintenance = new RoomMaintenance();
        maintenance.setRoomId(roomId);
        maintenance.setStartTime(day.atTime(10, 0));
        maintenance.setEndTime(day.atTime(10, 30));
        maintenance.setReason("设备检修");
        maintenance.setCreatedBy(adminId);
        maintenanceMapper.insert(maintenance);

        MockHttpSession reviewer = browserSession(userService.getById(adminId));
        mvc.perform(get("/appeal/review").session(reviewer))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(decision)))
                .andExpect(content().string(containsString("复核测试室")))
                .andExpect(content().string(not(containsString(appeal.getOriginalDecision()))));

        String api = "/api/admin/appeal/replacement-availability";
        var request = get(api).param("appealId", appeal.getId().toString())
                .param("roomId", roomId.toString()).param("date", day.toString());
        mvc.perform(request.session(browserSession(student))).andExpect(status().isForbidden());
        mvc.perform(request.session(reviewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.windows[0]", contains("08:00", "08:15", "08:30", "08:45", "09:00")))
                .andExpect(jsonPath("$.data.windows[1]", contains("09:45", "10:00")))
                .andExpect(jsonPath("$.data.windows[2]", contains("10:30", "10:45", "11:00")))
                .andExpect(jsonPath("$.data.windows[3][0]").value("11:15"))
                .andExpect(jsonPath("$.data.windows[3][3]").value("12:00"))
                .andExpect(jsonPath("$.data.windows[4]").doesNotExist());

        mvc.perform(post("/appeal/decide").session(reviewer).param("_csrf", "test-token")
                        .param("id", appeal.getId().toString()).param("status", "REVOKED")
                        .param("note", "已安排其他时段").param("replacementRoomId", roomId.toString())
                        .param("replacementStart", day + "T09:45").param("replacementEnd", day + "T10:00"))
                .andExpect(redirectedUrl("/appeal/review"));
        Appeal decided = appealMapper.selectById(appeal.getId());
        assertEquals("REVOKED", decided.getStatus());
        assertNotNull(decided.getReplacementReservationId());
        assertEquals(1, slotMapper.findByReservationId(decided.getReplacementReservationId()).size());
    }

    private Reservation insertReservation(Long roomId, LocalDateTime start, LocalDateTime end, ReservationStatus status) {
        Reservation reservation = new Reservation();
        reservation.setUserId(student.getId());
        reservation.setRoomId(roomId);
        reservation.setStartTime(start);
        reservation.setEndTime(end);
        reservation.setAttendeeCount(2);
        reservation.setReservationStatus(status.code());
        reservationMapper.insert(reservation);
        return reservation;
    }

    @Test
    @DisplayName("复核人不能是原审核人")
    void cannotSelfReviewAsOriginalApprover() {
        Reservation r = insertOverdue();
        r.setReservationStatus(ReservationStatus.REJECTED.code());
        r.setApprovedBy(adminId);
        r.setClosedAt(LocalDateTime.now());
        reservationMapper.updateById(r);

        Appeal appeal = appealService.submit(student.getId(), Appeal.TargetType.RESERVATION,
                r.getId(), "时段其实是空的", null);

        assertThrows(IllegalStateException.class,
                () -> appealService.decide(appeal.getId(), adminId, Appeal.Status.REVOKED, "改判"));
    }

    @Test
    @DisplayName("发布新规则版本后，判定立刻按新参数执行")
    void publishedRuleTakesEffect() {
        RuleParams before = ruleConfigService.currentParams();
        assertEquals(90, before.autoApproveCredit());

        Map<String, String> submitted = Map.of("AUTO_APPROVE_CREDIT", "95");
        ruleConfigService.publish(submitted, adminId, "集成测试：抬高自动通过线");

        RuleParams after = ruleConfigService.currentParams();
        assertEquals(95, after.autoApproveCredit());
        assertEquals(before.midCreditMin(), after.midCreditMin(), "未提交的参数应保持原值");
        assertTrue(ruleConfigService.history().size() >= 2, "应能看到历史版本");
    }

    @Test
    @DisplayName("非法参数不会落库——发布失败时版本号不前进")
    void invalidPublishDoesNotAdvanceVersion() {
        Integer before = ruleConfigService.currentVersion() == null
                ? null : ruleConfigService.currentVersion().getVersionNo();

        assertThrows(IllegalArgumentException.class,
                () -> ruleConfigService.publish(Map.of("AUTO_APPROVE_CREDIT", "999"), adminId, "越界"));

        Integer after = ruleConfigService.currentVersion() == null
                ? null : ruleConfigService.currentVersion().getVersionNo();
        assertEquals(before, after);
    }
}
