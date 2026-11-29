package com.wyc.demo03.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.service.MeetingRoomService;
import com.wyc.demo03.service.ReservationService;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;

/**
 * 会议室控制器 —— 处理会议室列表、新增、编辑、删除
 *
 * 权限控制：
 *   GET  /rooms           — 所有角色可访问（RoleInterceptor 只检查登录态）
 *   POST /room/add         — AdminInterceptor 拦截，只有管理员能访问
 *   POST /room/update      — AdminInterceptor 拦截
 *   POST /room/delete/{id} — AdminInterceptor 拦截
 *
 * 新增和修改的 MeetingRoom 参数直接绑定表单字段，业务校验在 Service 层完成。
 */
@Controller
public class RoomController {
    private final MeetingRoomService meetingRoomService;
    private final ReservationService reservationService;

    public RoomController(MeetingRoomService meetingRoomService, ReservationService reservationService) {
        this.meetingRoomService = meetingRoomService;
        this.reservationService = reservationService;
    }

    // ====================================================================
    // GET /rooms —— 会议室列表（支持关键词搜索）
    // ====================================================================
    // 两种查询模式：
    //   【有搜索关键词】→ 用 MyBatis-Plus 的 LambdaQueryWrapper 构造 LIKE 查询，
    //                    在 roomName 和 equipment 两个字段中模糊匹配
    //   【无搜索关键词】→ meetingRoomService.list() 返回全部会议室
    //
    // LambdaQueryWrapper 的优势：
    //   - 用 Java Lambda 表达式引用字段（MeetingRoom::getRoomName），
    //     避免手写字符串字段名导致的拼写错误和重构遗漏
    //   - 等价 SQL：
    //       SELECT * FROM t_meeting_room
    //       WHERE room_name LIKE '%keyword%' OR equipment LIKE '%keyword%'
    //
    // 角色信息传递：
    //   将 session.role 放入 model，前端 Thymeleaf 用 th:if 判断是否渲染
    //   "新增会议室"、"编辑"、"删除"等管理员专属按钮。
    @GetMapping("/rooms")
    public String list(String keyword, Model model, HttpSession session) {
        // 从 session 获取当前用户角色，传给前端用于条件渲染
        String role = (String) session.getAttribute("role");

        List<MeetingRoom> rooms;
        if (keyword != null && !keyword.isBlank()) {
            // ===== 有搜索关键词：模糊查询 =====
            // 构建查询条件：roomName LIKE '%keyword%' OR equipment LIKE '%keyword%'
            LambdaQueryWrapper<MeetingRoom> wrapper = new LambdaQueryWrapper<>();
            wrapper.like(MeetingRoom::getRoomName, keyword)    // 会议室名称模糊匹配
                    .or()                                       // OR 连接
                    .like(MeetingRoom::getEquipment, keyword);  // 设备列表模糊匹配
            rooms = meetingRoomService.list(wrapper);
        } else {
            // ===== 无搜索关键词：查询全部 =====
            rooms = meetingRoomService.list();
        }

        model.addAttribute("rooms", rooms);
        model.addAttribute("role", role);  // 前端用 th:if="${role == 'TEACHER'}" 控制按钮显示
        return "rooms";
    }

    @PostMapping("/room/add")
    public String add(MeetingRoom room, BindingResult binding, RedirectAttributes ra) {
        if (binding.hasErrors()) {
            ra.addFlashAttribute("info", "会议室表单有无效字段，请检查后重试");
            return "redirect:/rooms";
        }
        try {
            ra.addFlashAttribute("info", meetingRoomService.save(room) ? "会议室添加成功" : "会议室添加失败");
        } catch (IllegalArgumentException e) {
            ra.addFlashAttribute("info", e.getMessage());
        }
        return "redirect:/rooms";
    }

    @PostMapping("/room/update")
    public String update(MeetingRoom room, BindingResult binding, RedirectAttributes ra) {
        if (binding.hasErrors()) {
            ra.addFlashAttribute("info", "会议室表单有无效字段，请检查后重试");
            return "redirect:/rooms";
        }
        try {
            String result = meetingRoomService.updateRoom(room);
            if (result.startsWith("has_active:")) {
                ra.addFlashAttribute("info", "该会议室有" + result.substring(11) + "个活跃预约，无法设为维护中");
            } else if ("success".equals(result)) {
                ra.addFlashAttribute("info", "会议室信息更新成功");
            } else {
                ra.addFlashAttribute("info", "会议室不存在或已被删除，请刷新后重试");
            }
        } catch (IllegalArgumentException e) {
            ra.addFlashAttribute("info", e.getMessage());
        }
        return "redirect:/rooms";
    }

    @PostMapping("/room/delete/{id}")
    public String delete(@PathVariable Long id, RedirectAttributes ra) {
        String result = meetingRoomService.deleteRoom(id);
        if (result.startsWith("has_active:")) {
            ra.addFlashAttribute("info", "该会议室有" + result.substring(11) + "个活跃预约，无法删除");
        } else if ("has_history".equals(result)) {
            ra.addFlashAttribute("info", "该会议室有历史预约，无法删除。如需停止预约，可设为维护中");
        } else if ("has_bound_devices".equals(result)) {
            ra.addFlashAttribute("info", "该会议室已绑定设备，无法删除。如需停止预约，可设为维护中");
        } else if ("success".equals(result)) {
            ra.addFlashAttribute("info", "会议室已删除");
        } else {
            ra.addFlashAttribute("info", "会议室不存在或已被删除，请刷新后重试");
        }
        return "redirect:/rooms";
    }
}
