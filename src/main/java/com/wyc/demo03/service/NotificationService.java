package com.wyc.demo03.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wyc.demo03.common.Pagination;
import com.wyc.demo03.entity.Appeal;
import com.wyc.demo03.entity.MeetingRoom;
import com.wyc.demo03.entity.Notification;
import com.wyc.demo03.entity.Reservation;
import com.wyc.demo03.mapper.MeetingRoomMapper;
import com.wyc.demo03.mapper.NotificationMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Service
@RequiredArgsConstructor
public class NotificationService {
    private static final int BATCH_SIZE = 20;
    private static final String CLOSED_RESERVATIONS = "/my-reservations?status=2";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final NotificationMapper mapper;
    private final MeetingRoomMapper rooms;
    private final Clock clock;

    public record Notice(Long id, String title, String message, String destination, LocalDateTime createdAt) {
    }

    public List<Notice> unread(Long userId) {
        return mapper.selectList(newestFirst(userId).isNull(Notification::getReadAt).last("LIMIT " + BATCH_SIZE))
                .stream().map(n -> new Notice(n.getId(), n.getTitle(), n.getMessage(), n.getDestination(), n.getCreatedAt()))
                .toList();
    }

    public Page<Notification> history(Long userId, int page) {
        return mapper.selectPage(Pagination.bounded(page, BATCH_SIZE), newestFirst(userId));
    }

    public Notification findOwnedNotice(Long userId, Long id) {
        return mapper.selectOne(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getId, id).eq(Notification::getUserId, userId));
    }

    private LambdaQueryWrapper<Notification> newestFirst(Long userId) {
        return new LambdaQueryWrapper<Notification>()
                .eq(Notification::getUserId, userId)
                .orderByDesc(Notification::getCreatedAt, Notification::getId);
    }

    public void markRead(Long userId, List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > BATCH_SIZE) {
            throw new IllegalArgumentException("请选择本次显示的通知");
        }
        mapper.update(null, new LambdaUpdateWrapper<Notification>()
                .eq(Notification::getUserId, userId).in(Notification::getId, ids).isNull(Notification::getReadAt)
                .set(Notification::getReadAt, LocalDateTime.now(clock)));
    }

    public void reservationApproved(Reservation reservation) {
        notifyReservation(reservation, "预约已通过", "请在签到时限内到现场查看门禁屏幕上的签到码并签到。",
                "/my-reservations?status=1");
    }

    public void reservationRejected(Reservation reservation, String reason) {
        notifyReservation(reservation, "预约已被驳回", "原因：" + reason, CLOSED_RESERVATIONS);
    }

    public void reservationReleasedForNoShow(Reservation reservation, String reason) {
        notifyReservation(reservation, "预约已超时释放", "原因：" + reason, CLOSED_RESERVATIONS);
    }

    public void reservationCanceled(Reservation reservation, String source, String reason) {
        String title = switch (source) {
            case "TEACHER_OVERRIDE" -> "预约已被教师覆盖";
            case "ADMIN_OVERRIDE" -> "预约已被管理员覆盖";
            default -> "预约已被管理员取消";
        };
        notifyReservation(reservation, title, "原因：" + reason, CLOSED_RESERVATIONS);
    }

    private void notifyReservation(Reservation reservation, String title, String detail, String destination) {
        MeetingRoom room = rooms.selectById(reservation.getRoomId());
        String roomName = room == null ? "会议室 #" + reservation.getRoomId() : room.getRoomName();
        String message = "%s，%s 至 %s。%s".formatted(roomName,
                TIME.format(reservation.getStartTime()), TIME.format(reservation.getEndTime()), detail);
        create(reservation.getUserId(), title, message, destination);
    }

    public void appealDecided(Appeal appeal, Appeal.Status status) {
        String message = status.label() + "。";
        if (!status.label().equals(appeal.getReviewNote())) {
            message += appeal.getReviewNote();
        }
        if (appeal.getReplacementReservationId() != null) {
            message += " 已安排替代预约，请查看申诉结果。";
        }
        create(appeal.getUserId(), "申诉已复核", message, "/appeal#appeal-" + appeal.getId());
    }

    private void create(Long userId, String title, String message, String destination) {
        Notification notice = new Notification();
        notice.setUserId(userId);
        notice.setTitle(title);
        notice.setMessage(message);
        notice.setDestination(destination);
        notice.setCreatedAt(LocalDateTime.now(clock));
        mapper.insert(notice);
    }
}
