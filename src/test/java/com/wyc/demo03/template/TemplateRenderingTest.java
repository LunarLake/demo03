package com.wyc.demo03.template;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wyc.demo03.config.SlotProperties;
import com.wyc.demo03.entity.CreditAccount;
import com.wyc.demo03.entity.CreditLog;
import com.wyc.demo03.entity.RuleVersion;
import com.wyc.demo03.service.RuleConfigService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.thymeleaf.context.WebContext;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.thymeleaf.web.IWebExchange;
import org.thymeleaf.web.servlet.JakartaServletWebApplication;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模板渲染测试：现有 MockMvc 测试使用 InternalResourceViewResolver，不解析 Thymeleaf，
 * 因此消息类型、签到表单显隐等模板改动需要单独验证。
 */
class TemplateRenderingTest {

    private static SpringTemplateEngine engine() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        resolver.setCacheable(false);
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        return engine;
    }

    private static final JakartaServletWebApplication WEB_APPLICATION =
            JakartaServletWebApplication.buildApplication(new MockServletContext());

    private static WebContext context(String role, Map<String, Object> variables) {
        MockServletContext servletContext = new MockServletContext();
        MockHttpServletRequest request = new MockHttpServletRequest(servletContext);
        MockHttpServletResponse response = new MockHttpServletResponse();
        request.getSession().setAttribute("role", role);
        request.getSession().setAttribute("name", "测试用户");
        request.setAttribute("_csrf", "token");
        // Thymeleaf 3.1 起 WebContext 只接受 IWebExchange，不再有 (request, response, servletContext, ...) 构造器
        IWebExchange exchange = WEB_APPLICATION.buildExchange(request, response);
        return new WebContext(exchange, java.util.Locale.SIMPLIFIED_CHINESE, variables);
    }

    private static Map<String, Object> model(Object... pairs) {
        Map<String, Object> variables = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            variables.put((String) pairs[i], pairs[i + 1]);
        }
        return variables;
    }

    @Test
    void deviceAdminConfirmationNamesDeviceAndRoom() {
        String html = engine().process("device-admin", context("ADMIN", model(
                "channel", "log", "devices", List.of(
                        model("id", 3L, "deviceCode", "ROOM-A-01", "roomName", "研讨室A", "commands", List.of()),
                        model("id", 4L, "deviceCode", "UNBOUND-01", "commands", List.of())))));

        assertTrue(html.contains("data-confirm=\"向 ROOM-A-01（研讨室A）下发一次测试开锁？\""));
        assertTrue(html.contains("data-confirm=\"向 UNBOUND-01（未绑定房间）下发一次测试开锁？\""));
    }

    @Test
    void failedLoginRendersCacheBustedCaptchaAndKeepsSensitiveInputsEmpty() {
        String html = engine().process("login", context(null, model(
                "info", "验证码错误或已失效！", "captcha", "secret-captcha", "password", "secret-password")));

        assertTrue(html.contains("验证码错误或已失效！"));
        assertTrue(Pattern.compile("src=\"/verityImg\\?v=\\d+\"").matcher(html).find());
        assertTrue(html.contains("id=\"rememberUsername\""));
        assertTrue(html.contains("data-password-toggle aria-controls=\"password\""));
        assertFalse(html.contains("secret-captcha"));
        assertFalse(html.contains("secret-password"));
    }

    @Test
    void registerShowsErrorAndEscapesOnlyNonSensitiveValues() {
        String html = engine().process("register", context(null, model(
                "info", "用户名已存在，请更换！", "username", "user\"name", "name", "姓名&教研",
                "email", "user@example.org", "password", "secret-password", "captcha", "secret-captcha",
                "passwordConfirmation", "secret-confirmation")));

        assertTrue(html.contains("用户名已存在，请更换！"));
        assertTrue(html.contains("value=\"user&quot;name\""));
        assertTrue(html.contains("value=\"姓名&amp;教研\""));
        assertTrue(html.contains("value=\"user@example.org\""));
        assertTrue(html.contains("name=\"passwordConfirmation\""));
        assertTrue(html.contains("data-password-toggle aria-controls=\"passwordConfirmation\""));
        assertFalse(html.contains("secret-confirmation"));
        assertFalse(html.contains("secret-password"));
        assertFalse(html.contains("secret-captcha"));
    }

    @Test
    void roomsAlertUsesErrorStyleForFailuresAndSuccessStyleForSuccess() {
        SpringTemplateEngine engine = engine();
        Map<String, Object> failure = model("info", "该时段已被预约", "infoType", "danger", "rooms", List.of());
        String failed = engine.process("rooms", context("STUDENT", failure));
        assertTrue(failed.contains("alert-danger"), "失败消息必须显示为错误样式");
        assertFalse(failed.contains("alert-success"), "失败消息不能显示为成功样式");

        Map<String, Object> success = model("info", "会议室添加成功", "infoType", "success", "rooms", List.of());
        assertTrue(engine.process("rooms", context("STUDENT", success)).contains("alert-success"));
    }

    @Test
    void roomsWithoutMessageTypeDoesNotCrash() {
        String html = engine().process("rooms", context("STUDENT", model("rooms", List.of())));
        assertFalse(html.contains("alert-danger"));
    }

    @Test
    void approveListRendersFailureAndSuccessStyles() {
        SpringTemplateEngine engine = engine();
        String failed = engine.process("approve-list",
                context("ADMIN", model("info", "该申请已被处理", "infoType", "danger", "approvals", List.of())));
        assertTrue(failed.contains("alert-danger"));
        String approved = engine.process("approve-list",
                context("ADMIN", model("info", "审批通过，签到码：1234", "infoType", "success", "approvals", List.of())));
        assertTrue(approved.contains("alert-success"));
    }

    @Test
    void myReservationsSurfacesCancellationMessageAndRules() {
        Page<Map<String, Object>> page = new Page<>(1, 10);
        String html = engine().process("my-reservations", context("STUDENT",
                model("info", "已签到，无法取消", "infoType", "danger", "reservationPage", page)));
        assertTrue(html.contains("alert-danger"), "取消失败必须有可见提示");
        assertTrue(html.contains("自动释放"), "需说明超时未签到的后果");
    }

    @Test
    void checkInKeepsFormWhileUnfinishedAndHidesItWhenFinished() {
        SpringTemplateEngine engine = engine();
        String retry = engine.process("check-in", context("STUDENT",
                model("reservationId", 42L, "info", "签到码错误！", "infoType", "danger", "checkInFinished", false)));
        assertTrue(retry.contains("check-in-action"), "失败后必须保留可重试的表单");
        assertTrue(retry.contains("value=\"42\""), "重试必须保留预约标识");

        String finished = engine.process("check-in", context("STUDENT",
                model("reservationId", 42L, "info", "签到成功！", "infoType", "success", "checkInFinished", true)));
        assertFalse(finished.contains("check-in-action"), "签到完成后不应再显示重复提交表单");
    }

    @Test
    @DisplayName("我的预约：签到码不得出现在网页，只提示去门禁屏幕")
    void myReservationsNeverRendersCheckInCode() {
        Page<Map<String, Object>> page = new Page<>(1, 10);
        Map<String, Object> row = new HashMap<>();
        row.put("id", 1L);
        row.put("roomName", "研讨室A");
        row.put("attendee_count", 2);
        row.put("start_time", LocalDateTime.of(2026, 11, 28, 14, 0));
        row.put("end_time", LocalDateTime.of(2026, 11, 28, 15, 0));
        row.put("reservation_status", 1);
        row.put("checkInCode", "1234");
        row.put("attend_status", 0);
        page.setRecords(List.of(row));

        String html = engine().process("my-reservations", context("STUDENT",
                model("reservationPage", page, "viewNow", row.get("start_time"),
                        "checkinPolicy", new SlotProperties())));

        assertTrue(html.contains("/reservation/check-in/1"));
        assertFalse(html.contains("/reservation/cancel/1"));
        assertFalse(html.contains("1234"),
                "签到码是「到场凭证」，一旦能在网页看到，学生坐在宿舍就能签到");
        assertTrue(html.contains("门禁屏幕"), "必须告诉用户去哪里看码");
    }

    @Test
    void reservationActionsCloseAtCheckInDeadlineAndReservationEnd() {
        LocalDateTime start = LocalDateTime.of(2026, 11, 28, 14, 0);
        LocalDateTime end = start.plusMinutes(15);
        Page<Map<String, Object>> page = new Page<>(1, 10);
        Map<String, Object> row = model("id", 42L, "roomName", "研讨室A", "start_time", start,
                "end_time", end, "reservation_status", 1);
        page.setRecords(List.of(row));
        Map<String, Object> variables = model("reservationPage", page, "checkinPolicy", new SlotProperties(),
                "viewNow", start.plusMinutes(5));
        SpringTemplateEngine template = engine();

        String atDeadline = template.process("my-reservations", context("STUDENT", variables));
        assertFalse(atDeadline.contains("/reservation/check-in/42"));
        assertTrue(atDeadline.contains("签到已截止"));

        row.put("reservation_status", 6);
        variables.put("viewNow", end.minusSeconds(1));
        assertTrue(template.process("my-reservations", context("STUDENT", variables))
                .contains("/reservation/open-door/42"));
        variables.put("viewNow", end);
        String atEnd = template.process("my-reservations", context("STUDENT", variables));
        assertFalse(atEnd.contains("/reservation/open-door/42"));
        assertTrue(atEnd.contains("开门时段已结束"));
    }

    @Test
    @DisplayName("排期板渲染：图例、网格容器、底部操作栏都在")
    void boardRendersShellAndLegend() {
        String html = engine().process("board", context("STUDENT",
                model("date", "2026-10-21", "today", false,
                        "prevDate", "2026-10-20", "nextDate", "2026-10-22")));

        assertTrue(html.contains("data-board"), "需要给前端一个挂载点");
        assertTrue(html.contains("id=\"boardGrid\""), "网格容器必须存在");
        assertTrue(html.contains("可预约"), "图例必须说明可预约颜色");
        assertTrue(html.contains("有人待审批"), "图例必须区分「有人待审」，否则用户以为选不了");
        assertTrue(html.contains("我的预约"), "我的预约要单独一个颜色");
        assertTrue(html.contains("提交预约"), "底部操作栏必须可直接提交");
        assertTrue(html.contains("board.js"), "排期逻辑在独立脚本里");
    }

    @Test
    @DisplayName("排期板：起止可独立微调，不依赖拖拽也能改起点")
    void boardProvidesStartEndAdjustControls() {
        String html = engine().process("board", context("STUDENT",
                model("date", "2026-10-21", "today", true,
                        "prevDate", "2026-10-20", "nextDate", "2026-10-22")));

        assertTrue(html.contains("id=\"selAdjust\""), "需要起止微调控件的挂载点");
        assertTrue(html.contains("data-adjust=\"from\""), "起点必须能单独调整");
        assertTrue(html.contains("data-adjust=\"to\""), "终点必须能单独调整");
        assertTrue(html.contains("id=\"fromLabel\""), "起点时间要能读出来");
        assertTrue(html.contains("id=\"toLabel\""), "终点时间要能读出来");
    }

    @Test
    @DisplayName("排期板：带 roomId 进来才渲染定位标记，避免空属性")
    void boardMarksFocusRoomOnlyWhenProvided() {
        String withFocus = engine().process("board", context("STUDENT",
                model("date", "2026-10-21", "today", true,
                        "prevDate", "2026-10-20", "nextDate", "2026-10-22",
                        "focusRoomId", 3L)));
        assertTrue(withFocus.contains("data-focus-room=\"3\""),
                "从会议室卡片进入时要把目标房间交给前端做定位");

        String withoutFocus = engine().process("board", context("STUDENT",
                model("date", "2026-10-21", "today", true,
                        "prevDate", "2026-10-20", "nextDate", "2026-10-22")));
        assertFalse(withoutFocus.contains("data-focus-room"),
                "没有目标房间时不应渲染该属性");
    }

    // ==================== P3 新增页面 ====================

    @Test
    @DisplayName("信用页：分数、三档阈值说明、流水行都要渲染出来")
    void creditPageRendersScoreAndRows() {
        CreditAccount account = new CreditAccount();
        account.setUserId(7L);
        account.setScore(88);
        account.setUpdatedAt(LocalDateTime.of(2026, 10, 20, 9, 30));

        LocalDateTime cutoff = LocalDateTime.of(2026, 10, 13, 14, 0);
        Map<String, Object> eligible = model("id", 11L, "created_at", cutoff,
                "reason_code", "NO_SHOW", "delta", -10, "operator", "SYSTEM", "roomName", "研讨室A");
        Map<String, Object> expired = model("id", 12L, "created_at", cutoff.minusSeconds(1), "delta", -10);
        Map<String, Object> awarded = model("id", 13L, "created_at", cutoff.plusDays(1), "delta", 2);
        Map<String, Object> submitted = model("id", 14L, "created_at", cutoff.plusDays(1), "delta", -10,
                "credit_appeal_id", 31L, "credit_appeal_status", "SUBMITTED");
        Map<String, Object> revoked = model("id", 15L, "created_at", cutoff.minusDays(1), "delta", -20,
                "credit_appeal_id", 32L, "credit_appeal_status", "REVOKED");

        String html = engine().process("credit", context("STUDENT", model(
                "account", account, "logs", List.of(eligible, expired, awarded, submitted, revoked),
                "creditAppealCutoff", cutoff, "reasons", CreditLog.Reason.values(),
                "autoCredit", 90, "midCredit", 70, "baseCredit", 60, "cleanAward", 5)));

        assertTrue(html.contains("88"), "分数必须显示");
        assertTrue(html.contains("90") && html.contains("70") && html.contains("60"),
                "三档阈值来自当前规则版本，不能写死");
        assertTrue(html.contains("NO_SHOW"), "流水原因要显示");
        assertTrue(html.contains("-10"), "扣分数值要显示");
        assertEquals(1, countOccurrences(html, "href=\"/appeal/new?"));
        assertTrue(html.contains("href=\"/appeal/new?type=CREDIT&amp;targetId=11\""));
        assertTrue(html.contains("已过申诉期限"));
        assertTrue(html.contains("href=\"/appeal#appeal-31\"") && html.contains("待复核"));
        assertTrue(html.contains("href=\"/appeal#appeal-32\"") && html.contains("扣分已撤销"));
        assertFalse(html.contains("${"), "不能残留未解析的表达式");
    }

    @Test
    void creditAppealFormKeepsTheDeductionId() {
        String html = engine().process("appeal-new", context("STUDENT", model("type", "CREDIT", "targetId", 91L)));
        assertTrue(html.contains("name=\"type\" value=\"CREDIT\""));
        assertTrue(html.contains("name=\"targetId\" value=\"91\""));
        assertTrue(html.contains("href=\"/credit#credit-ledger\""));
        assertTrue(html.contains("系统撤销该笔扣分"));
    }

    @Test
    @DisplayName("申诉列表：空表时给引导文案，不报错")
    void appealListRendersEmptyState() {
        String html = engine().process("appeal", context("STUDENT", model("appeals", List.of())));
        assertTrue(html.contains("还没有申诉记录"));
        assertTrue(html.contains("预约申诉仅记录复核结论"));
        assertTrue(html.contains("如需使用已释放的时段，请重新预约"));
    }

    @Test
    @DisplayName("申诉复核台：待办与已办结两张表都能渲染")
    void appealReviewRendersBothTables() {
        Map<String, Object> pending = new HashMap<>();
        pending.put("id", 1L);
        pending.put("target_type", "RESERVATION");
        pending.put("target_id", 42L);
        pending.put("reason", "时段其实是空的");
        pending.put("evidence", "会议纪要 <附件> & 现场记录");
        pending.put("decisionText", "教师预约了同一房间的重叠时段，系统取消了这笔预约。");
        pending.put("roomName", "一号会议室");
        pending.put("start_time", LocalDateTime.of(2026, 10, 21, 10, 0));
        pending.put("end_time", LocalDateTime.of(2026, 10, 21, 10, 30));
        pending.put("created_at", LocalDateTime.of(2026, 10, 20, 9, 0));
        pending.put("due_at", LocalDateTime.of(2026, 10, 23, 9, 0));
        pending.put("applicantName", "学生一");
        Map<String, Object> decided = model("id", 2L, "target_type", "CREDIT", "target_id", 90L,
                "applicantName", "学生二", "status", "REVOKED", "decided_at", LocalDateTime.of(2026, 10, 22, 9, 0));

        String html = engine().process("appeal-review", context("ADMIN", model(
                "pending", List.of(pending), "decided", List.of(decided), "overdue", 1, "failedAppealId", 1L)));

        assertTrue(html.contains("学生一") && html.contains("学生二"));
        assertTrue(html.contains("<option value=\"UPHELD\">维持原判</option>"));
        assertTrue(html.matches("(?s).*<textarea\\b[^>]*name=\"note\"[^>]*\\brequired\\b[^>]*>.*"));
        assertTrue(html.contains("<option value=\"REVOKED\">申诉成立</option>"));
        assertFalse(html.contains("<option value=\"PARTIAL\""));
        assertTrue(html.contains("一号会议室") && html.contains("2026-10-21 10:00 至 2026-10-21 10:30"));
        assertTrue(html.contains("系统取消了这笔预约"));
        assertTrue(html.contains("data-availability-url=\"/api/admin/appeal/replacement-availability\""));
        assertTrue(html.contains("已超过应办结时间"));
        assertTrue(html.contains("会议纪要 &lt;附件&gt; &amp; 现场记录"));
        assertFalse(html.contains("<附件>"));
        assertTrue(html.contains("class=\"small text-break\">—</td>"));
        assertTrue(html.contains("href=\"#appeal-1\"") && html.contains("id=\"appeal-1\""));
        assertTrue(html.contains("id=\"appeal-2\""));
    }

    @Test
    @DisplayName("规则配置页：按白名单渲染参数，且带范围提示")
    void ruleConfigPageRendersWhitelist() {
        var params = java.util.Arrays.stream(com.wyc.demo03.domain.RuleParamKey.values())
                .map(k -> new RuleConfigService.ParamView(k.name(), k.label(), k.unit(),
                        k.min(), k.max(), k.defaultValue(), k.defaultValue(), k.description()))
                .toList();

        RuleVersion version = new RuleVersion();
        version.setVersionNo(1);
        version.setEffectiveFrom(LocalDateTime.of(2026, 10, 20, 9, 0));

        String html = engine().process("rule-config", context("ADMIN", model(
                "params", params, "version", version, "history", List.of())));

        assertEquals(com.wyc.demo03.domain.RuleParamKey.values().length,
                countOccurrences(html, "name=\"AUTO_APPROVE_CREDIT\"")
                        + countOccurrences(html, "name=\"MID_CREDIT_MIN\"")
                        + countOccurrences(html, "name=\"MID_MAX_DURATION_MINUTES\"")
                        + countOccurrences(html, "name=\"AUTO_APPROVE_DAILY_LIMIT\"")
                        + countOccurrences(html, "name=\"MAX_CONTINUOUS_MINUTES\"")
                        + countOccurrences(html, "name=\"MANUAL_REVIEW_HEADCOUNT\"")
                        + countOccurrences(html, "name=\"MANUAL_REVIEW_DUE_HOURS\"")
                        + countOccurrences(html, "name=\"BASE_RULE_MIN_CREDIT\"")
                        + countOccurrences(html, "name=\"TEACHER_OVERRIDE_HOURS\""));
        assertTrue(html.contains("基础规则"), "必须说明基础规则只读");
        assertTrue(html.contains("新版本"), "必须说明每次保存会生成新版本");
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = text.indexOf(needle);
        while (idx >= 0) {
            count++;
            idx = text.indexOf(needle, idx + needle.length());
        }
        return count;
    }
}
