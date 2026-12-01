package com.wyc.demo03.controller;

import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.User;
import com.wyc.demo03.service.AttendanceRecordService;
import com.wyc.demo03.service.LoginAttemptService;
import com.wyc.demo03.service.AccessService;
import com.wyc.demo03.service.RoomBoardService;
import com.wyc.demo03.service.MeetingRoomService;
import com.wyc.demo03.service.ReservationService;
import com.wyc.demo03.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.view.InternalResourceViewResolver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * Controller 层集成测试（standalone MockMvc，不启动 Spring 容器）。
 * 覆盖 MainController / ReservationController / RoomController / LogController 的主要路由分支。
 */
@ExtendWith(MockitoExtension.class)
class ControllerLayerTest {

    @Mock
    private UserService userService;
    @Mock
    private MeetingRoomService meetingRoomService;
    @Mock
    private AccessService accessService;
    @Mock
    private RoomBoardService roomBoardService;
    @Mock
    private com.wyc.demo03.service.RuleConfigService ruleConfigService;
    private final com.wyc.demo03.config.SlotProperties slotProps = new com.wyc.demo03.config.SlotProperties();
    @Mock
    private AttendanceRecordService attendanceRecordService;
    @Mock
    private ReservationService reservationService;
    @Mock
    private LoginAttemptService loginAttemptService;

    private MockMvc mockMvc;
    private MainController mainController;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(ruleConfigService.currentParams())
                .thenReturn(com.wyc.demo03.domain.RuleParams.defaults());
        mainController = new MainController(userService, meetingRoomService,
                attendanceRecordService, reservationService, loginAttemptService);
        ReservationController reservationController = new ReservationController(reservationService, meetingRoomService, accessService, roomBoardService, ruleConfigService, slotProps, java.time.Clock.systemDefaultZone());
        RoomController roomController = new RoomController(meetingRoomService, reservationService);
        com.wyc.demo03.service.LogService logService = org.mockito.Mockito.mock(com.wyc.demo03.service.LogService.class);
        org.mockito.Mockito.lenient().when(logService.list()).thenReturn(java.util.List.of());
        LogController logController = new LogController(logService, reservationService, attendanceRecordService);
        InternalResourceViewResolver viewResolver = new InternalResourceViewResolver();
        viewResolver.setPrefix("/WEB-INF/views/");
        viewResolver.setSuffix(".html");
        mockMvc = MockMvcBuilders.standaloneSetup(mainController, reservationController, roomController, logController)
                .setViewResolvers(viewResolver)
                .build();
    }

    // ============ 页面路由 ============

    @Test
    void loginPageRenders() throws Exception {
        mockMvc.perform(get("/login"))
                .andExpect(status().isOk())
                .andExpect(view().name("login"));
    }

    @Test
    void registerPageRenders() throws Exception {
        mockMvc.perform(get("/register"))
                .andExpect(status().isOk())
                .andExpect(view().name("register"));
    }

    @Test
    void logoutRedirectsToLogin() throws Exception {
        mockMvc.perform(get("/logout"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    @Test
    void roomsPageRenders() throws Exception {
        mockMvc.perform(get("/rooms"))
                .andExpect(status().isOk())
                .andExpect(view().name("rooms"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/room/add", "/room/update"})
    void roomWritesRejectMalformedCapacity(String path) throws Exception {
        mockMvc.perform(post(path)
                        .param("roomName", "会议室")
                        .param("capacity", "abc")
                        .param("roomStatus", "0"))
                .andExpect(redirectedUrl("/rooms"))
                .andExpect(flash().attribute("info", "会议室表单有无效字段，请检查后重试"));
        verifyNoInteractions(meetingRoomService);
    }

    @Test
    void addRoomShowsValidationMessage() throws Exception {
        when(meetingRoomService.save(any(MeetingRoom.class)))
                .thenThrow(new IllegalArgumentException("会议室名称不能为空白"));

        mockMvc.perform(post("/room/add")
                        .param("roomName", "   ")
                        .param("capacity", "6")
                        .param("roomStatus", "0"))
                .andExpect(redirectedUrl("/rooms"))
                .andExpect(flash().attribute("info", "会议室名称不能为空白"));
    }

    @Test
    void updateRoomShowsMissingRecordMessage() throws Exception {
        when(meetingRoomService.updateRoom(any(MeetingRoom.class))).thenReturn("not_found");

        mockMvc.perform(post("/room/update")
                        .param("id", "99")
                        .param("roomName", "会议室")
                        .param("capacity", "6")
                        .param("roomStatus", "0"))
                .andExpect(redirectedUrl("/rooms"))
                .andExpect(flash().attribute("info", "会议室不存在或已被删除，请刷新后重试"));
    }

    @Test
    void deleteRoomShowsMissingRecordMessage() throws Exception {
        when(meetingRoomService.deleteRoom(99L)).thenReturn("not_found");

        mockMvc.perform(post("/room/delete/99"))
                .andExpect(redirectedUrl("/rooms"))
                .andExpect(flash().attribute("info", "会议室不存在或已被删除，请刷新后重试"));
    }

    @Test
    void deleteRoomShowsReservationHistoryMessage() throws Exception {
        when(meetingRoomService.deleteRoom(99L)).thenReturn("has_history");

        mockMvc.perform(post("/room/delete/99"))
                .andExpect(redirectedUrl("/rooms"))
                .andExpect(flash().attribute("info", "该会议室有历史预约，无法删除。如需停止预约，可设为维护中"));
    }

    @Test
    void deleteRoomShowsBoundDeviceMessage() throws Exception {
        when(meetingRoomService.deleteRoom(99L)).thenReturn("has_bound_devices");

        mockMvc.perform(post("/room/delete/99"))
                .andExpect(redirectedUrl("/rooms"))
                .andExpect(flash().attribute("info", "该会议室已绑定设备，无法删除。如需停止预约，可设为维护中"));
    }

    @Test
    void checkInPageRenders() throws Exception {
        mockMvc.perform(get("/reservation/check-in/42"))
                .andExpect(status().isOk())
                .andExpect(view().name("check-in"))
                .andExpect(model().attribute("reservationId", 42L));
    }

    @Test
    void dashboardPageRenders() throws Exception {
        mockMvc.perform(get("/admin/dashboard"))
                .andExpect(status().isOk())
                .andExpect(view().name("dashboard"));
    }

    // ============ 登录流程 ============

    @Test
    void loginActionRejectsMissingCaptcha() throws Exception {
        mockMvc.perform(post("/loginAction")
                        .param("username", "admin")
                        .param("password", "admin123")
                        .param("captcha", "AAAA"))
                .andExpect(status().isOk())
                .andExpect(view().name("login"))
                .andExpect(model().attribute("info", "验证码错误或已失效！"));
    }

    @Test
    void loginActionRejectsBlockedAccount() throws Exception {
        // Arrange：验证码正确但账号处于锁定状态
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("verityCode", "ABCD");
        when(loginAttemptService.isBlocked(anyString(), anyString())).thenReturn(true);

        // Act & Assert
        mockMvc.perform(post("/loginAction")
                        .session(session)
                        .param("username", "admin")
                        .param("password", "admin123")
                        .param("captcha", "abcd"))
                .andExpect(status().isOk())
                .andExpect(view().name("login"))
                .andExpect(model().attribute("info", "登录失败次数过多，请15分钟后再试！"));
    }

    @Test
    void loginActionSuccessRedirectsHome() throws Exception {
        // Arrange：验证码正确、未锁定、密码正确
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("verityCode", "ABCD");
        User user = new User();
        user.setId(1L);
        user.setUsername("admin");
        user.setName("系统管理员");
        user.setRole("ADMIN");
        user.setEmail("admin@example.com");
        when(loginAttemptService.isBlocked(anyString(), anyString())).thenReturn(false);
        when(userService.login("admin", "admin123")).thenReturn(user);

        // Act & Assert
        mockMvc.perform(post("/loginAction")
                        .session(session)
                        .param("username", "admin")
                        .param("password", "admin123")
                        .param("captcha", "abcd"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/"));
    }

    @Test
    void loginActionWrongPasswordShowsError() throws Exception {
        // Arrange：验证码正确但密码错误
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("verityCode", "ABCD");
        when(loginAttemptService.isBlocked(anyString(), anyString())).thenReturn(false);
        when(userService.login("admin", "wrong")).thenReturn(null);

        // Act & Assert
        mockMvc.perform(post("/loginAction")
                        .session(session)
                        .param("username", "admin")
                        .param("password", "wrong")
                        .param("captcha", "abcd"))
                .andExpect(status().isOk())
                .andExpect(view().name("login"))
                .andExpect(model().attribute("info", "用户名或密码错误！"));
    }

    // ============ 注册流程 ============

    @Test
    void registerActionRejectsWrongCaptchaAndPreservesOnlyEditableDetails() throws Exception {
        org.springframework.test.util.ReflectionTestUtils.setField(mainController, "registrationEnabled", true);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("verityCode", "ABCD");

        mockMvc.perform(post("/registerAction").session(session)
                        .param("username", "newuser")
                        .param("password", "123456")
                        .param("passwordConfirmation", "123456")
                        .param("name", "新用户")
                        .param("email", "newuser@example.org")
                        .param("captcha", "AAAA"))
                .andExpect(status().isOk())
                .andExpect(view().name("register"))
                .andExpect(model().attribute("info", "验证码错误或已失效！"))
                .andExpect(model().attribute("username", "newuser"))
                .andExpect(model().attribute("name", "新用户"))
                .andExpect(model().attribute("email", "newuser@example.org"))
                .andExpect(model().attributeDoesNotExist("user", "password", "passwordConfirmation", "captcha"));
        assertNull(session.getAttribute("verityCode"));
        verifyNoInteractions(userService);
    }

    @Test
    void registerActionRejectsBlankFields() throws Exception {
        org.springframework.test.util.ReflectionTestUtils.setField(mainController, "registrationEnabled", true);
        mockMvc.perform(post("/registerAction")
                        .param("username", "")
                        .param("password", "")
                        .param("name", "新用户")
                        .param("captcha", "AAAA"))
                .andExpect(status().isOk())
                .andExpect(view().name("register"))
                .andExpect(model().attribute("info", "请填写完整的注册信息！"))
                .andExpect(model().attribute("name", "新用户"));
        verifyNoInteractions(userService);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "123457")
    void registerActionRejectsMissingOrMismatchedPasswordConfirmation(String confirmation) throws Exception {
        org.springframework.test.util.ReflectionTestUtils.setField(mainController, "registrationEnabled", true);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("verityCode", "ABCD");
        var request = post("/registerAction").session(session)
                .param("username", "newuser")
                .param("password", "123456")
                .param("name", "新用户")
                .param("captcha", "ABCD");
        if (confirmation != null) {
            request.param("passwordConfirmation", confirmation);
        }

        mockMvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(view().name("register"))
                .andExpect(model().attribute("info", "两次输入的密码不一致！"))
                .andExpect(model().attributeDoesNotExist("password", "passwordConfirmation"));
        verifyNoInteractions(userService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"username", "name", "email"})
    void registerActionRejectsValuesWiderThanDatabaseColumns(String field) throws Exception {
        org.springframework.test.util.ReflectionTestUtils.setField(mainController, "registrationEnabled", true);
        String longEmail = "a".repeat(60) + "@" + "b".repeat(36) + ".com";
        String submitted = "email".equals(field) ? longEmail : "字".repeat(51);
        String message = "email".equals(field) ? "请输入有效邮箱，长度不能超过 100 个字符！"
                : "用户名和姓名各不能超过 50 个字符！";

        mockMvc.perform(post("/registerAction")
                        .param("username", "username".equals(field) ? submitted : "newuser")
                        .param("password", "123456")
                        .param("passwordConfirmation", "123456")
                        .param("name", "name".equals(field) ? submitted : "新用户")
                        .param("email", "email".equals(field) ? submitted : "newuser@example.org")
                        .param("captcha", "ABCD"))
                .andExpect(status().isOk())
                .andExpect(view().name("register"))
                .andExpect(model().attribute("info", message))
                .andExpect(model().attribute(field, submitted));
        verifyNoInteractions(userService);
    }

    @Test
    void registerActionShowsDuplicateUsernameError() throws Exception {
        org.springframework.test.util.ReflectionTestUtils.setField(mainController, "registrationEnabled", true);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("verityCode", "ABCD");
        doThrow(new DuplicateKeyException("uk_username")).when(userService).register(any(User.class));

        mockMvc.perform(post("/registerAction").session(session)
                        .param("username", "existing")
                        .param("password", "123456")
                        .param("passwordConfirmation", "123456")
                        .param("name", "新用户")
                        .param("captcha", "ABCD"))
                .andExpect(status().isOk())
                .andExpect(view().name("register"))
                .andExpect(model().attribute("info", "用户名已存在，请更换！"))
                .andExpect(model().attribute("username", "existing"))
                .andExpect(model().attributeDoesNotExist("user", "password", "passwordConfirmation", "captcha"));
    }

    @Test
    void registerSuccessRedirectsToLoginAndShowsMessageOnce() throws Exception {
        org.springframework.test.util.ReflectionTestUtils.setField(mainController, "registrationEnabled", true);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("verityCode", "ABCD");
        String username = "𠮷".repeat(50);

        mockMvc.perform(post("/registerAction").session(session)
                        .param("username", username)
                        .param("password", "123456")
                        .param("passwordConfirmation", "123456")
                        .param("name", "新用户")
                        .param("captcha", "abcd")
                        .param("id", "101")
                        .param("role", "ADMIN"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"))
                .andExpect(flash().attribute("info", "注册成功，请登录！"));
        mockMvc.perform(get("/login").session(session))
                .andExpect(view().name("login"))
                .andExpect(model().attribute("info", "注册成功，请登录！"));
        mockMvc.perform(get("/login").session(session))
                .andExpect(view().name("login"))
                .andExpect(model().attributeDoesNotExist("info"));

        ArgumentCaptor<User> user = ArgumentCaptor.forClass(User.class);
        verify(userService).register(user.capture());
        assertEquals(username, user.getValue().getUsername());
        assertNull(user.getValue().getId());
        assertNull(user.getValue().getRole());
    }

    // ============ 预约/审批流程 ============

    @Test
    void applyWithInvalidDataRedirectsToBoard() throws Exception {
        mockMvc.perform(post("/reservation/apply"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reservation/board"));
    }

    @Test
    @DisplayName("申请被规则拒绝时回到排期板并带出规则给出的原因")
    void applyRejectedShowsRuleMessage() throws Exception {
        // Arrange
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("Id", 1L);
        session.setAttribute("role", "STUDENT");
        when(reservationService.submit(any(), any(), any()))
                .thenReturn(com.wyc.demo03.service.ReservationService.SubmitResult
                        .fail("B04_OCCUPIED", "所选时段已被占用，请选择其他时间"));

        // Act & Assert
        mockMvc.perform(post("/reservation/apply")
                        .session(session)
                        .param("roomId", "1")
                        .param("startTime", "2026-08-13T10:00:00")
                        .param("endTime", "2026-08-13T11:00:00")
                        .param("attendeeCount", "5")
                        .param("_csrf", "token"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reservation/board"))
                .andExpect(flash().attribute("info", "所选时段已被占用，请选择其他时间"));
    }

    @Test
    @DisplayName("自动通过后跳到「我的预约」，且提示里不得出现签到码")
    void applyAutoApprovedRedirectsToMyReservations() throws Exception {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("Id", 1L);
        session.setAttribute("role", "STUDENT");
        when(reservationService.submit(any(), any(), any()))
                .thenReturn(com.wyc.demo03.service.ReservationService.SubmitResult.ok(
                        9L, com.wyc.demo03.domain.ReservationStatus.APPROVED, "自动通过", "1234"));

        mockMvc.perform(post("/reservation/apply")
                        .session(session)
                        .param("roomId", "1")
                        .param("startTime", "2026-08-13T10:00:00")
                        .param("endTime", "2026-08-13T11:00:00")
                        .param("attendeeCount", "5")
                        .param("_csrf", "token"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/my-reservations"))
                .andExpect(flash().attribute("infoType", "success"))
                // 签到码是到场凭证，任何网页响应里都不能出现
                .andExpect(flash().attribute("info",
                        org.hamcrest.Matchers.not(
                                org.hamcrest.Matchers.containsString("1234"))));
    }

    @Test
    void approveListRenders() throws Exception {
        mockMvc.perform(get("/reservation/approve-list"))
                .andExpect(status().isOk())
                .andExpect(view().name("approve-list"));
    }

    @Test
    void myReservationsRendersWithPagination() throws Exception {
        // Arrange
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("Id", 1L);
        when(reservationService.findByUserIdWithRoomPage(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 10));

        // Act & Assert
        mockMvc.perform(get("/my-reservations").session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("my-reservations"));
    }

    @Test
    void checkInActionWithWrongCodeShowsError() throws Exception {
        // Arrange
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("Id", 1L);
        when(reservationService.checkIn(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenReturn("wrong_code");

        // Act & Assert
        mockMvc.perform(post("/reservation/check-in-action")
                        .session(session)
                        .param("reservationId", "1")
                        .param("code", "0000"))
                .andExpect(status().isOk())
                .andExpect(view().name("check-in"))
                .andExpect(model().attribute("info", "签到码错误！"));
    }

    @Test
    void detailRedirectsWhenReservationMissing() throws Exception {
        // Arrange
        when(reservationService.findDetailById(99L)).thenReturn(null);

        // Act & Assert
        mockMvc.perform(get("/reservation/detail/99"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reservation/approve-list"));
    }

    @Test
    void homeRendersWithCounts() throws Exception {
        // Arrange
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("Id", 1L);
        LambdaQueryChainWrapper<MeetingRoom> roomQuery = org.mockito.Mockito.mock(LambdaQueryChainWrapper.class);
        when(meetingRoomService.lambdaQuery()).thenReturn(roomQuery);
        when(roomQuery.eq(any(), eq(0))).thenReturn(roomQuery);
        when(roomQuery.count()).thenReturn(1L);
        when(attendanceRecordService.countTodayCheckIn()).thenReturn(2);

        com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper<com.wyc.demo03.entity.Reservation> chain =
                org.mockito.Mockito.mock(com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper.class);
        when(reservationService.lambdaQuery()).thenReturn(chain);
        when(chain.eq(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(chain);
        when(chain.count()).thenReturn(0L);

        // Act & Assert
        mockMvc.perform(get("/").session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("home"))
                .andExpect(model().attribute("availableRoomCount", 1L))
                .andExpect(model().attribute("todayCheckIn", 2));
    }

    @Test
    void approveSuccessRedirectsWithCode() throws Exception {
        // Arrange
        when(reservationService.approve(org.mockito.ArgumentMatchers.eq(1L), any()))
                .thenReturn(com.wyc.demo03.service.ReservationService.ApproveResult.ok("1234"));

        // Act & Assert
        mockMvc.perform(post("/reservation/approve").param("id", "1"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reservation/approve-list"));
    }

    @Test
    void approveFailureRedirectsWithError() throws Exception {
        // Arrange
        when(reservationService.approve(org.mockito.ArgumentMatchers.eq(1L), any()))
                .thenReturn(com.wyc.demo03.service.ReservationService.ApproveResult
                        .fail("state_changed", "该申请已被处理，请刷新后重试"));

        // Act & Assert
        mockMvc.perform(post("/reservation/approve").param("id", "1"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reservation/approve-list"));
    }

    @Test
    void rejectRedirectsToApproveList() throws Exception {
        // Act & Assert
        mockMvc.perform(post("/reservation/reject").param("id", "1"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reservation/approve-list"));
    }

    @Test
    @DisplayName("旧的 /reservation/new 一律重定向到排期板（房间校验已在排期板里做）")
    void legacyNewReservationRedirectsToBoard() throws Exception {
        mockMvc.perform(get("/reservation/new").param("roomId", "1"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reservation/board"));

        // 不带 roomId 也要能跳，避免收藏夹旧链接 500
        mockMvc.perform(get("/reservation/new"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reservation/board"));
    }

    @Test
    @DisplayName("排期板页面可打开")
    void boardPageRenders() throws Exception {
        mockMvc.perform(get("/reservation/board"))
                .andExpect(status().isOk())
                .andExpect(view().name("board"));
    }

    @Test
    @DisplayName("从会议室卡片进入排期板时带上房间定位参数")
    void boardPageAcceptsRoomId() throws Exception {
        mockMvc.perform(get("/reservation/board").param("roomId", "3"))
                .andExpect(status().isOk())
                .andExpect(view().name("board"))
                .andExpect(model().attribute("focusRoomId", 3L));
    }

    @Test
    void logsPageRendersWithPagination() throws Exception {
        // Arrange：分页查询链返回空页
        com.wyc.demo03.service.LogService logService = org.mockito.Mockito.mock(com.wyc.demo03.service.LogService.class);
        com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper<com.wyc.demo03.entity.Log> chain =
                org.mockito.Mockito.mock(com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper.class);
        when(logService.lambdaQuery()).thenReturn(chain);
        when(chain.like(org.mockito.ArgumentMatchers.anyBoolean(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(chain);
        when(chain.orderByDesc(org.mockito.ArgumentMatchers.<com.baomidou.mybatisplus.core.toolkit.support.SFunction<com.wyc.demo03.entity.Log, ?>>any())).thenReturn(chain);
        when(chain.page(org.mockito.ArgumentMatchers.any())).thenReturn(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20));

        mockMvc = MockMvcBuilders.standaloneSetup(
                        new MainController(userService, meetingRoomService, attendanceRecordService, reservationService, loginAttemptService),
                        new ReservationController(reservationService, meetingRoomService, accessService, roomBoardService, ruleConfigService, slotProps, java.time.Clock.systemDefaultZone()),
                        new RoomController(meetingRoomService, reservationService),
                        new LogController(logService, reservationService, attendanceRecordService))
                .setViewResolvers(new InternalResourceViewResolver("/WEB-INF/views/", ".html"))
                .build();

        // Act & Assert
        mockMvc.perform(get("/admin/logs"))
                .andExpect(status().isOk())
                .andExpect(view().name("logs"));
    }
}
