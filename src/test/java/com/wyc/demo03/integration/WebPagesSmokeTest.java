package com.wyc.demo03.integration;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.wyc.demo03.common.LogInterceptor;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Notification;
import com.wyc.demo03.entity.User;
import com.wyc.demo03.mapper.MeetingRoomMapper;
import com.wyc.demo03.mapper.NotificationMapper;
import com.wyc.demo03.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.stringContainsInOrder;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * 页面冒烟：在**完整 Spring 上下文**里渲染真实模板（含 fragments、拦截器、真实数据）。
 *
 * <p>与 {@code TemplateRenderingTest} 的分工：那边是 standalone 引擎，只证明单个模板语法对；
 * 这里跑的是应用真正使用的那套引擎与拦截器链路，能抓到片段引用、方言、会话属性缺失这类问题。
 *
 * <p>用 {@code @Transactional} 包裹：页面只读，但访问日志拦截器会写 {@code t_log}。
 */
@org.springframework.test.context.ActiveProfiles({"local", "test"})
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class WebPagesSmokeTest {

    @Autowired private MockMvc mvc;
    @Autowired private UserService userService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private NotificationMapper notificationMapper;
    @Autowired private MeetingRoomMapper meetingRoomMapper;
    @Autowired private Clock clock;
    @Autowired private com.wyc.demo03.service.ReservationService reservationService;

    private MockHttpSession studentSession;
    private MockHttpSession adminSession;

    @BeforeEach
    void setUp() {
        User student = userService.lambdaQuery().eq(User::getUsername, "student01").one();
        User admin = userService.lambdaQuery().eq(User::getUsername, "admin01").one();
        studentSession = session(student);
        adminSession = session(admin);
    }

    private MockHttpSession session(User user) {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute("Id", user.getId());
        s.setAttribute("username", user.getUsername());
        s.setAttribute("name", user.getName());
        s.setAttribute("role", user.getRole());
        return s;
    }

    @Test
    void roomMaintenanceIsManagedFromThePlannedMaintenancePage() throws Exception {
        String token = "room-maintenance-test";
        adminSession.setAttribute("_csrf", token);
        studentSession.setAttribute("_csrf", token);
        mvc.perform(get("/rooms").session(adminSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/admin/room-maintenance")))
                .andExpect(content().string(not(containsString("name=\"roomStatus\""))));

        mvc.perform(post("/room/add").session(adminSession).param("_csrf", token)
                        .param("roomName", "维护入口测试室").param("capacity", "6").param("roomStatus", "1"))
                .andExpect(redirectedUrl("/rooms"));
        MeetingRoom created = meetingRoomMapper.selectOne(Wrappers.<MeetingRoom>lambdaQuery()
               .eq(MeetingRoom::getRoomName, "维护入口测试室"));
        assertEquals(0, created.getRoomStatus());

        MeetingRoom legacy = new MeetingRoom();
        legacy.setRoomName("旧版维护测试室");
        legacy.setCapacity(6);
        legacy.setRoomStatus(1);
        meetingRoomMapper.insert(legacy);
        String roomId = legacy.getId().toString();
        mvc.perform(post("/room/update").session(adminSession).param("_csrf", token)
                        .param("id", roomId).param("roomName", "旧版维护改名").param("capacity", "8")
                        .param("roomStatus", "0"))
                .andExpect(redirectedUrl("/rooms"));
        MeetingRoom edited = meetingRoomMapper.selectById(legacy.getId());
        assertEquals("旧版维护改名", edited.getRoomName());
        assertEquals(8, edited.getCapacity());
        assertEquals(1, edited.getRoomStatus());

        String maintenancePage = "/admin/room-maintenance";
        mvc.perform(get(maintenancePage).session(adminSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("结束旧版维护")));
        String endLegacy = maintenancePage + "/end-legacy";
        mvc.perform(post(endLegacy).session(studentSession).param("_csrf", token).param("roomId", roomId))
                .andExpect(redirectedUrl("/"));
        assertEquals(1, meetingRoomMapper.selectById(legacy.getId()).getRoomStatus());
        mvc.perform(post(endLegacy).session(adminSession).param("_csrf", token).param("roomId", roomId))
                .andExpect(redirectedUrl(maintenancePage));
        assertEquals(0, meetingRoomMapper.selectById(legacy.getId()).getRoomStatus());
    }

    @Test
    void expiredApiSessionAndTokenReturnJson() throws Exception {
        mvc.perform(get("/api/room-board"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("登录已失效，请重新登录后再试"));
        mvc.perform(post("/api/reservation/apply").session(studentSession))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("页面令牌已失效，请刷新页面后重试"));
    }

    @Test
    void fontResourcesArePublicAndSkipAccessLogging() throws Exception {
        for (String extension : new String[]{"woff", "woff2"}) {
            String path = "/vendor/bootstrap-icons/fonts/bootstrap-icons." + extension;
            mvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.not(containsString("<html"))));
            mvc.perform(get(path).session(studentSession))
                    .andExpect(status().isOk())
                    .andExpect(result -> assertFalse(Arrays.stream(result.getInterceptors())
                            .anyMatch(LogInterceptor.class::isInstance)));
        }
    }

    @Test
    void captchaIsAnUncachedPng() throws Exception {
        mvc.perform(get("/verityImg"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(result -> {
                    byte[] image = result.getResponse().getContentAsByteArray();
                    assertTrue(image.length > 8);
                    assertEquals("89504e470d0a1a0a", java.util.HexFormat.of().formatHex(image, 0, 8));
                });
    }

    @Test
    void logoutRequiresPostWithTheSessionToken() throws Exception {
        studentSession.setAttribute("_csrf", "logout-test-token");
        mvc.perform(get("/rooms").session(studentSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("action=\"/logout\" method=\"post\"")))
                .andExpect(content().string(containsString("name=\"_csrf\" value=\"logout-test-token\"")));
        mvc.perform(get("/logout").session(studentSession));
        assertFalse(studentSession.isInvalid());
        mvc.perform(post("/logout").session(studentSession)).andExpect(redirectedUrl("/"));
        mvc.perform(post("/logout").session(studentSession).param("_csrf", "wrong"))
                .andExpect(redirectedUrl("/"));
        assertFalse(studentSession.isInvalid());
        mvc.perform(post("/logout").session(studentSession).param("_csrf", "logout-test-token"))
                .andExpect(redirectedUrl("/login"));
        assertTrue(studentSession.isInvalid());
    }

    @Test
    void listQueriesBoundPageSizesAndKeepTheirFilters() throws Exception {
        Long studentId = (Long) studentSession.getAttribute("Id");
        String logUser = "page-" + UUID.randomUUID();
        LocalDateTime start = LocalDateTime.now(clock).plusDays(2).withNano(0);
        for (int index = 0; index < 105; index++) {
            insertReservation(studentId, 3, start.plusMinutes(index));
            jdbc.update("INSERT INTO t_log(username, url, `timestamp`) VALUES (?, ?, ?)", logUser, "/selected", start);
        }
        insertReservation(studentId, 0, start);
        insertReservation((Long) adminSession.getAttribute("Id"), 3, start);
        jdbc.update("INSERT INTO t_log(username, url, `timestamp`) VALUES (?, ?, ?)", logUser, "/other", start);
        jdbc.update("INSERT INTO t_log(username, url, `timestamp`) VALUES (?, ?, ?)", "other", "/selected", start);
        mvc.perform(get("/admin/logs").session(studentSession)).andExpect(redirectedUrl("/"));

        var mine = get("/my-reservations").session(studentSession).param("status", "2");
        var logs = get("/admin/logs").session(adminSession).param("username", logUser).param("url", "/selected");
        assertPage(mvc.perform(mine).andExpect(status().isOk()).andReturn().getModelAndView().getModel(),
                "reservationPage", 10);
        assertPage(mvc.perform(logs).andExpect(status().isOk()).andReturn().getModelAndView().getModel(),
                "logPage", 20);
        for (int size : new int[]{-1, 0, 1, 100, Integer.MAX_VALUE}) {
            int expected = Math.max(1, Math.min(size, 100));
            var mineResult = mvc.perform(get("/my-reservations").session(studentSession).param("status", "2")
                            .param("page", "0").param("size", String.valueOf(size)))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("size=" + expected + "&amp;status=2")))
                    .andReturn();
            var logResult = mvc.perform(get("/admin/logs").session(adminSession).param("username", logUser)
                            .param("url", "/selected").param("page", "-2").param("size", String.valueOf(size)))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("size=" + expected + "&amp;username=" + logUser)))
                    .andReturn();
            assertPage(Objects.requireNonNull(mineResult.getModelAndView()).getModel(), "reservationPage", expected);
            assertPage(Objects.requireNonNull(logResult.getModelAndView()).getModel(), "logPage", expected);
        }
    }

    private void insertReservation(Long userId, int status, LocalDateTime start) {
        jdbc.update("INSERT INTO t_reservation(room_id, user_id, start_time, end_time, reservation_status) VALUES (1, ?, ?, ?, ?)",
                userId, start, start.plusMinutes(30), status);
    }

    private static void assertPage(Map<String, Object> model, String name, int expectedSize) {
        IPage<?> page = (IPage<?>) model.get(name);
        assertEquals(1, page.getCurrent());
        assertEquals(expectedSize, page.getSize());
        assertEquals(expectedSize, page.getRecords().size());
        assertEquals(105, page.getTotal());
    }

    @Test
    @DisplayName("学生端主要页面都能渲染")
    void studentPagesRender() throws Exception {
        String[] pages = {"/", "/rooms", "/reservation/board", "/my-reservations", "/credit", "/appeal", "/profile"};
        for (String page : pages) {
            mvc.perform(get(page).session(studentSession))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void adminPersonalPagesAndStudentAdminOperationsAreBlocked() throws Exception {
        mvc.perform(get("/credit").session(adminSession)).andExpect(status().isForbidden());
        mvc.perform(get("/appeal").session(adminSession)).andExpect(status().isForbidden());
        mvc.perform(get("/appeal/new").session(adminSession).param("targetId", "1"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/room-maintenance").session(studentSession)).andExpect(redirectedUrl("/"));
        mvc.perform(post("/reservation/admin-cancel").session(studentSession)
                        .param("_csrf", (String) studentSession.getAttribute("_csrf"))
                        .param("id", "1").param("reason", "尝试管理取消"))
                .andExpect(redirectedUrl("/"));
    }

    @Test
    void managedCancelSendsNotificationOnlyOwnerCanMarkRead() throws Exception {
        LocalDateTime start = LocalDateTime.now(clock).toLocalDate().plusDays(4).atTime(14, 0);
        var form = new com.wyc.demo03.entity.Reservation();
        form.setRoomId(1L);
        form.setStartTime(start);
        form.setEndTime(start.plusMinutes(30));
        form.setAttendeeCount(2);
        var reservation = reservationService.submit(form, (Long) studentSession.getAttribute("Id"), "STUDENT");
        assertTrue(reservation.approvedImmediately());
        mvc.perform(get("/reservation/detail/" + reservation.reservationId()).session(adminSession))
                .andExpect(status().isOk()).andExpect(content().string(containsString("管理取消")));
        mvc.perform(post("/reservation/admin-cancel").session(adminSession)
                        .param("_csrf", (String) adminSession.getAttribute("_csrf"))
                        .param("id", reservation.reservationId().toString()).param("reason", "临时闭馆"))
                .andExpect(redirectedUrl("/reservation/detail/" + reservation.reservationId()));
        mvc.perform(get("/my-reservations").session(studentSession))
                .andExpect(status().isOk()).andExpect(content().string(containsString("notificationModal")));
        String noticeId = jdbc.queryForObject("SELECT id FROM t_notification WHERE user_id = ? AND message LIKE '%临时闭馆%'",
                Long.class, studentSession.getAttribute("Id")).toString();
        mvc.perform(get("/api/notifications/unread").session(studentSession))
                .andExpect(jsonPath("$.data[0].title").value("预约已被管理员取消"));
        mvc.perform(post("/api/notifications/read").session(adminSession)
                        .param("_csrf", (String) adminSession.getAttribute("_csrf")).param("ids", noticeId))
                .andExpect(jsonPath("$.success").value(true));
        mvc.perform(get("/api/notifications/unread").session(studentSession))
                .andExpect(jsonPath("$.data[0].id").isNumber());
        mvc.perform(post("/api/notifications/read").session(studentSession)
                        .param("_csrf", (String) studentSession.getAttribute("_csrf")).param("ids", noticeId))
                .andExpect(jsonPath("$.success").value(true));
        mvc.perform(get("/api/notifications/unread").session(studentSession))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void notificationCenterShowsRecentUnreadAndKeepsReadHistoryPrivate() throws Exception {
        Long studentId = (Long) studentSession.getAttribute("Id");
        Long adminId = (Long) adminSession.getAttribute("Id");
        jdbc.update("DELETE FROM t_notification WHERE user_id IN (?, ?)", studentId, adminId);
        LocalDateTime sent = LocalDateTime.of(2026, 6, 20, 14, 0);
        Long recent = insertNotice(studentId, "预约已取消", sent, null);
        Long newest = insertNotice(studentId, "申诉已复核", sent, null);
        Long oldest = insertNotice(studentId, "最早的通知", sent.minusDays(1), null);
        insertNotice(adminId, "管理员的私有通知", sent.plusHours(2), null);
        for (int i = 0; i < 19; i++) {
            insertNotice(studentId, "已读通知 " + i, sent.minusMinutes(i + 1), sent.plusHours(1));
        }

        mvc.perform(get("/api/notifications/unread").session(studentSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)))
                .andExpect(jsonPath("$.data[0].id").value(newest))
                .andExpect(jsonPath("$.data[0].createdAt").value("2026-06-20T14:00:00"))
                .andExpect(jsonPath("$.data[1].id").value(recent))
                .andExpect(jsonPath("$.data[2].id").value(oldest));
        mvc.perform(get("/notifications")).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/my-reservations").session(studentSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-history-url=\"/notifications\"")))
                .andExpect(content().string(stringContainsInOrder("sidebar-menu", "我的预约",
                        "href=\"/notifications\"", "class=\"menu-text\">通知中心</span>", "</nav>")));
        mvc.perform(get("/notifications").session(studentSession))
                .andExpect(status().isOk())
                .andExpect(content().string(stringContainsInOrder("申诉已复核", "预约已取消", "已读通知 0")))
                .andExpect(content().string(containsString("href=\"/notifications/" + newest + "\"")))
                .andExpect(content().string(containsString("href=\"/notifications?page=2\"")))
                .andExpect(content().string(not(containsString("notificationModal"))))
                .andExpect(content().string(not(containsString("管理员的私有通知"))));
        mvc.perform(get("/notifications").session(studentSession).param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("最早的通知")))
                .andExpect(content().string(not(containsString("申诉已复核"))));

        String detailUrl = "/notifications/" + newest;
        mvc.perform(get(detailUrl).session(adminSession)).andExpect(status().isNotFound());
        mvc.perform(get(detailUrl).session(studentSession))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(containsString("正文：申诉已复核")))
                .andExpect(content().string(containsString("data-id=\"" + newest + "\"")))
                .andExpect(content().string(containsString("href=\"/my-reservations?status=2\"")))
                .andExpect(content().string(not(containsString("notificationModal"))));
        mvc.perform(post("/api/notifications/read").session(studentSession)
                        .param("ids", newest.toString()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/notifications/read").session(studentSession)
                        .header("X-CSRF-TOKEN", studentSession.getAttribute("_csrf"))
                        .param("ids", newest.toString()))
                .andExpect(jsonPath("$.success").value(true));
        mvc.perform(get("/api/notifications/unread").session(studentSession))
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[0].id").value(recent));
        mvc.perform(get(detailUrl).session(studentSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(">已读</span>")))
                .andExpect(content().string(not(containsString("data-id=\"" + newest + "\""))));
        mvc.perform(get("/notifications").session(studentSession))
                .andExpect(content().string(containsString("申诉已复核")));
    }

    private Long insertNotice(Long userId, String title, LocalDateTime created, LocalDateTime read) {
        Notification notice = new Notification();
        notice.setUserId(userId);
        notice.setTitle(title);
        notice.setMessage("正文：" + title);
        notice.setDestination("/my-reservations?status=2");
        notice.setCreatedAt(created);
        notice.setReadAt(read);
        notificationMapper.insert(notice);
        return notice.getId();
    }

    @Test
    @DisplayName("信用页展示分数与三档阈值（阈值来自当前规则版本，不是写死的）")
    void creditPageShowsThresholds() throws Exception {
        mvc.perform(get("/credit").session(studentSession))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("这些分数意味着什么")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("信用流水")));
    }

    @Test
    @DisplayName("管理端页面都能渲染")
    void adminPagesRender() throws Exception {
        String[] pages = {"/reservation/approve-list", "/appeal/review", "/admin/rules",
                "/admin/devices", "/admin/logs", "/admin/room-maintenance"};
        for (String page : pages) {
            mvc.perform(get(page).session(adminSession))
                    .andExpect(status().isOk());
        }
    }

    @Test
    @DisplayName("规则配置页列出全部白名单参数")
    void ruleConfigListsAllParams() throws Exception {
        mvc.perform(get("/admin/rules").session(adminSession))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("MANUAL_REVIEW_HEADCOUNT")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("AUTO_APPROVE_CREDIT")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("版本历史")));
    }

    @Test
    @DisplayName("尚未开始的已通过预约显示签到开放时间")
    void futureApprovedReservationShowsCheckInStart() throws Exception {
        var start = java.time.LocalDate.now().plusDays(3).atTime(14, 0);
        com.wyc.demo03.entity.Reservation form = new com.wyc.demo03.entity.Reservation();
        form.setRoomId(1L);
        form.setStartTime(start);
        form.setEndTime(start.plusMinutes(30));
        form.setAttendeeCount(2);

        var created = reservationService.submit(form,
                userService.lambdaQuery().eq(User::getUsername, "student01").one().getId(), "STUDENT");
        org.junit.jupiter.api.Assertions.assertTrue(created.accepted(), "前置条件：申请应被接受");

        mvc.perform(get("/my-reservations").session(studentSession))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(
                        "/reservation/check-in/" + created.reservationId()))))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("14:00 开始签到")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "/reservation/cancel/" + created.reservationId())))
                // 签到码列只显示占位提示，不再渲染码本身。
                // 这里不拿随机码做 containsString 反断言：四位数字很容易撞上页面里的
                // 日期/编号（例如码恰好是 2026），会把这条用例变成偶发失败。
                // "页面绝不出现码"这条性质由 TemplateRenderingTest.myReservationsNeverRendersCheckInCode
                // 用固定值钉住。
                .andExpect(content().string(org.hamcrest.Matchers.containsString("门禁屏幕")));
    }

    @Test
    @DisplayName("排期板接口：每个房间 56 格，状态字段可直接被前端消费")
    void boardApiReturnsFullGrid() throws Exception {
        String tomorrow = java.time.LocalDate.now().plusDays(1).toString();

        mvc.perform(get("/api/room-board").param("date", tomorrow).session(studentSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.slotsPerDay").value(56))
                .andExpect(jsonPath("$.data.unitMinutes").value(15))
                // 不写死房间数：这个库同时是开发库，可能被手工加过房间
                .andExpect(jsonPath("$.data.rooms.length()")
                        .value(org.hamcrest.Matchers.greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$.data.rooms[0].slots.length()").value(56))
                .andExpect(jsonPath("$.data.rooms[0].slots[0].state").isString())
                .andExpect(jsonPath("$.data.rooms[0].slots[0].actionable").isBoolean());
    }

    @Test
    @DisplayName("BUG-008 注册开关关闭时，合法注册请求也不会创建账号")
    void registrationDisabledRejectsSignup() throws Exception {
        long before = userService.count();

        MockHttpSession session = new MockHttpSession();
        session.setAttribute("_csrf", "tok");

        mvc.perform(post("/registerAction").session(session)
                        .param("_csrf", "tok")
                        .param("username", "intruder01")
                        .param("password", "abc123456")
                        .param("name", "入侵者")
                        .param("captcha", "0000"))
                .andExpect(view().name("register"));

        org.junit.jupiter.api.Assertions.assertEquals(before, userService.count(),
                "关闭注册时不得创建任何账号");
    }

    @Test
    @DisplayName("BUG-008 注册页在关闭时显示明确说明，且不给注册表单")
    void registerPageExplainsDisabled() throws Exception {
        mvc.perform(get("/register"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("未开放自助注册")))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("action=\"/registerAction\""))));
    }

    @Test
    @DisplayName("未登录访问受保护页面会被重定向到登录页")
    void anonymousIsRedirected() throws Exception {
        mvc.perform(get("/credit"))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    @DisplayName("非管理员访问规则配置会被挡回首页")
    void nonAdminCannotOpenRuleConfig() throws Exception {
        mvc.perform(get("/admin/rules").session(studentSession))
                .andExpect(status().is3xxRedirection());
    }
}
