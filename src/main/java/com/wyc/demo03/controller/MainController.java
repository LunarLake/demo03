package com.wyc.demo03.controller;

import cn.hutool.captcha.CaptchaUtil;
import cn.hutool.captcha.LineCaptcha;
import cn.hutool.core.lang.Validator;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.entity.User;
import com.wyc.demo03.service.AttendanceRecordService;
import com.wyc.demo03.service.LoginAttemptService;
import com.wyc.demo03.service.MeetingRoomService;
import com.wyc.demo03.service.ReservationService;
import com.wyc.demo03.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;

/**
 * 主控制器 —— 处理首页、登录、注册、验证码、注销
 * 路由映射关系（Controller ↔ Thymeleaf 模板）：
 *   GET  /, /index           → 返回 "home"  → templates/home.html
 *   GET  /login              → 返回 "login" → templates/login.html
 *   GET  /register           → 返回 "register" → templates/register.html
 *   GET  /verityImg          → 输出图片流，不返回视图
 *   POST /loginAction        → 登录成功重定向 /，失败返回 login 视图
 *   POST /registerAction     → 注册成功重定向 /login，失败返回 register 视图
 *   POST /logout             → 使 session 失效，重定向 /login
 */
@Controller
public class MainController {

    /**
     * 注册开关。演示环境默认关闭（计划 C16/Q4）：账号由管理员初始化，
     * 开放注册会让"谁能进这个系统"失去控制。
     */
    @org.springframework.beans.factory.annotation.Value("${app.registration.enabled:false}")
    private boolean registrationEnabled;
    private final UserService userService;
    private final MeetingRoomService meetingRoomService;
    private final AttendanceRecordService attendanceRecordService;
    private final ReservationService reservationService;
    private final LoginAttemptService loginAttemptService;

    /**
     * 构造器注入（推荐方式，取代 @Autowired 字段注入）
     * 优点：依赖不可变（final）、方便单元测试（可以手动 new 并传入 mock）
     */
    public MainController(UserService userService, MeetingRoomService meetingRoomService,
                          AttendanceRecordService attendanceRecordService,
                          ReservationService reservationService,
                          LoginAttemptService loginAttemptService) {
        this.userService = userService;
        this.meetingRoomService = meetingRoomService;
        this.attendanceRecordService = attendanceRecordService;
        this.reservationService = reservationService;
        this.loginAttemptService = loginAttemptService;
    }

    // ====================================================================
    // GET / 或 /index —— 首页看板
    // ====================================================================
    // 渲染首页，向模型注入四个统计数据，前端用 Bootstrap 卡片展示。
    @GetMapping("/")
    public String home(Model model, HttpSession session) {
        // 从 session 获取当前登录用户 ID（在 loginAction 中写入）
        Long userId = (Long) session.getAttribute("Id");

        model.addAttribute("availableRoomCount", meetingRoomService.lambdaQuery()
                .eq(MeetingRoom::getRoomStatus, 0).count());
        model.addAttribute("todayCheckIn", attendanceRecordService.countTodayCheckIn());

        // 我的预约数：MyBatis-Plus 的 lambdaQuery 等价于
        //   SELECT COUNT(*) FROM t_reservation WHERE user_id = #{userId}
        model.addAttribute("myReservationCount",
            userId != null ? reservationService.lambdaQuery()
                .eq(Reservation::getUserId, userId).count() : 0);

        // 待审批数：status=0 的预约（所有学生的待审批申请）
        model.addAttribute("pendingCount",
            reservationService.lambdaQuery()
                .eq(Reservation::getReservationStatus, 0).count());

        return "home";
    }

    // ====================================================================
    // GET /login —— 登录页面
    // ====================================================================
    // 页面通过单独的 /verityImg 请求生成验证码。
    @GetMapping("/login")
    public String login() {
        return "login";
    }

    // ====================================================================
    // GET /register —— 注册页面
    // ====================================================================
    @GetMapping("/register")
    public String register(Model model) {
        if (!registrationEnabled) {
            model.addAttribute("registrationDisabled", true);
        }
        return "register";
    }

    // ====================================================================
    // GET /verityImg —— 生成图形验证码
    // ====================================================================
    // 使用 Hu Tool 的 LineCaptcha（线段干扰验证码）生成 200×100 像素的 PNG 图片。
    //   1. 生成随机验证码文本（如 "A3B9"）
    //   2. 把文本存入 session.verityCode（供 loginAction 对比）
    //   3. 把 PNG 图片直接写入 response 输出流（浏览器 <img> 标签自动渲染）
    @GetMapping("/verityImg")
    public void verityImg(HttpServletResponse response, HttpSession session) throws IOException {
        // 创建 200×100 像素的线段干扰验证码
        LineCaptcha lineCaptcha = CaptchaUtil.createLineCaptcha(200, 100);

        // 验证码文本存入 session，后续登录时比对
        session.setAttribute("verityCode", lineCaptcha.getCode());

        // 重试必须重新获取验证码，避免浏览器复用已失效的图片
        response.setContentType("image/png");
        response.setHeader("Cache-Control", "no-store");
        lineCaptcha.write(response.getOutputStream());
    }

    // ====================================================================
    // POST /loginAction —— 处理登录表单提交
    // ====================================================================
    //【第一步】验证码校验 — session 中取 verityCode 与用户输入比对
    //【第二步】用户名密码校验 — 调用 UserServiceImpl.login()
    @PostMapping("/loginAction")
    public String loginAction(String username, String password, String captcha,
                              HttpSession session, HttpServletRequest request, Model model) {
        // ---- 第一步：验证码校验 ----
        // 取出 session 中的验证码文本（由 verityImg() 写入）
        String code = (String) session.getAttribute("verityCode");
        // ★ 立即删除，防止同一个验证码被多次使用（重放攻击）
        session.removeAttribute("verityCode");

        // 验证码为空（session 过期）或不匹配 → 拒绝登录
        if (code == null || !code.equalsIgnoreCase(captcha)) {
            model.addAttribute("info", "验证码错误或已失效！");
            return "login";  // 回到登录页，不创建 session
        }

        // ---- 第二步：暴力破解限流检查 ----
        // 验证码可被 OCR/打码平台绕过，后端按 "用户名|IP" 计数兜底：
        // 连续失败 5 次锁定 15 分钟（见 LoginAttemptService）
        String ip = request.getRemoteAddr();
        if (loginAttemptService.isBlocked(username, ip)) {
            model.addAttribute("info", "登录失败次数过多，请15分钟后再试！");
            return "login";
        }

        // ---- 第三步：用户名密码校验 ----
        // UserServiceImpl.login() 内部调用 BCrypt.checkpw() 比对密码哈希
        User user = userService.login(username, password);

        if (user != null) {
            // ===== 登录成功：防 Session Fixation → 重建 session =====
            // 为什么要重建 session？
            //   攻击者可能预先在浏览器中设置一个已知的 JSESSIONID，
            //   如果服务端复用这个 session，攻击者就可以劫持登录态。
            //   销毁旧 session + 创建新 session = 旧的 JSESSIONID 彻底失效。
            session.invalidate();                          // 销毁旧 session
            HttpSession newSession = request.getSession(true);  // 创建全新 session

            // 向新 session 写入用户信息（后续所有请求都从这里读取）
            newSession.setAttribute("username", user.getUsername());  // RoleInterceptor 认证检查
            newSession.setAttribute("Id", user.getId());              // 预约操作的身份标识
            newSession.setAttribute("name", user.getName());          // header.html 显示用户名
            newSession.setAttribute("role", user.getRole());          // AdminInterceptor + 侧边栏
            newSession.setAttribute("email", user.getEmail());        // 预留

            // 登录成功 → 清除该 key 的失败计数
            loginAttemptService.reset(username, ip);

            return "redirect:/";  // POST-Redirect-GET 模式，防止刷新页面重复提交表单
        } else {
            // 登录失败：记录一次失败（累计 5 次触发 15 分钟锁定）
            loginAttemptService.recordFailure(username, ip);
            model.addAttribute("info", "用户名或密码错误！");
            return "login";
        }
    }

    // ====================================================================
    // POST /registerAction —— 处理注册表单提交
    // ====================================================================
    @PostMapping("/registerAction")
    public String registerAction(@RequestParam(required = false) String username,
                                 @RequestParam(required = false) String password,
                                 @RequestParam(required = false) String passwordConfirmation,
                                 @RequestParam(required = false) String name,
                                 @RequestParam(required = false) String email,
                                 @RequestParam(required = false) String captcha,
                                 HttpSession session, Model model, RedirectAttributes redirectAttributes) {
        if (!registrationEnabled) {
            model.addAttribute("registrationDisabled", true);
            return "register";
        }

        model.addAttribute("username", username);
        model.addAttribute("name", name);
        model.addAttribute("email", email);
        if (username == null || username.isBlank() || password == null || password.isBlank()
                || name == null || name.isBlank()) {
            model.addAttribute("info", "请填写完整的注册信息！");
            return "register";
        }
        if (!password.equals(passwordConfirmation)) {
            model.addAttribute("info", "两次输入的密码不一致！");
            return "register";
        }
        if (username.codePointCount(0, username.length()) > 50 || name.codePointCount(0, name.length()) > 50) {
            model.addAttribute("info", "用户名和姓名各不能超过 50 个字符！");
            return "register";
        }
        if (email != null && !email.isBlank()
                && (email.codePointCount(0, email.length()) > 100 || !Validator.isEmail(email))) {
            model.addAttribute("info", "请输入有效邮箱，长度不能超过 100 个字符！");
            return "register";
        }

        String code = (String) session.getAttribute("verityCode");
        session.removeAttribute("verityCode");
        if (code == null || !code.equalsIgnoreCase(captcha)) {
            model.addAttribute("info", "验证码错误或已失效！");
            return "register";
        }

        User user = new User();
        user.setUsername(username);
        user.setPassword(password);
        user.setName(name);
        user.setEmail(email == null || email.isBlank() ? null : email);
        try {
            userService.register(user);
        } catch (DuplicateKeyException e) {
            model.addAttribute("info", "用户名已存在，请更换！");
            return "register";
        }

        redirectAttributes.addFlashAttribute("info", "注册成功，请登录！");
        return "redirect:/login";
    }

    // ====================================================================
    // POST /logout —— 注销登录
    // ====================================================================
    @PostMapping("/logout")
    public String logout(HttpSession session) {
        session.invalidate();
        return "redirect:/login";
    }
}
