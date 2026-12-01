package com.wyc.demo03.domain;

import com.wyc.demo03.entity.CreditLog;

import java.util.Objects;
import java.util.regex.Pattern;

public final class AppealDecisionText {
    private static final Pattern RESERVATION_SNAPSHOT = Pattern.compile(
            "^预约状态 (\\d{1,3})；判定路径 [^；]*；命中规则 [^；]*；原因 (.*)$", Pattern.DOTALL);
    private static final Pattern CREDIT_SNAPSHOT = Pattern.compile(
            "^信用变动 (\\S+)（(-?\\d+) 分），(.*)$", Pattern.DOTALL);

    private AppealDecisionText() {
    }

    private static String reservation(ReservationStatus status, String source, String reason) {
        String decision = switch (status) {
            case CANCELED -> switch (Objects.toString(source, "")) {
                case "TEACHER_OVERRIDE" -> "教师预约了同一房间的重叠时段，系统取消了这笔预约。";
                case "ADMIN_OVERRIDE" -> "管理员预约了同一房间的重叠时段，系统取消了这笔预约。";
                case "ADMIN" -> "管理员取消了这笔预约，原时段已释放。";
                case "USER" -> "申请人主动取消了这笔预约。";
                default -> "这笔预约已取消。";
            };
            case REJECTED -> "这笔预约申请未通过。";
            case TIMEOUT_RELEASED -> "这笔预约已超时释放。";
            default -> "原预约状态为「" + status.label() + "」。";
        };
        return "被教师的预约覆盖，请重新选择时段".equals(reason) && "TEACHER_OVERRIDE".equals(source)
                ? decision : withReason(decision, reason);
    }

    private static String credit(String code, String points, String note) {
        String label;
        try {
            label = CreditLog.Reason.of(code).label();
        } catch (IllegalArgumentException ex) {
            label = "信用记录";
        }
        return withReason("因「" + label + "」扣除 " + points.replaceFirst("^-", "") + " 分。", note);
    }

    /** 把处理快照里的状态码转换成文案，保留当时记录的原因。 */
    public static String display(String snapshot, String source) {
        if (snapshot == null || snapshot.isBlank()) {
            return "未记录原处理情况。";
        }
        var booking = RESERVATION_SNAPSHOT.matcher(snapshot);
        if (booking.matches()) {
            var status = ReservationStatus.ofOrNull(Integer.valueOf(booking.group(1)));
            if (status != null) {
                return reservation(status, source, booking.group(2));
            }
        }
        var credit = CREDIT_SNAPSHOT.matcher(snapshot);
        if (credit.matches()) {
            return credit(credit.group(1), credit.group(2), credit.group(3));
        }
        return snapshot;
    }

    private static String withReason(String decision, String reason) {
        if (reason == null || reason.isBlank() || "无".equals(reason)) {
            return decision;
        }
        return decision + " 原因：" + reason;
    }
}
