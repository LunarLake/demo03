package com.wyc.demo03.domain;

import com.wyc.demo03.entity.Reservation;

import java.time.LocalDateTime;

import static com.wyc.demo03.common.RoleConstant.ADMIN;
import static com.wyc.demo03.common.RoleConstant.STUDENT;
import static com.wyc.demo03.common.RoleConstant.TEACHER;

public final class ReservationPolicy {
    private ReservationPolicy() {
    }

    public static boolean booksDirectly(String role) {
        return TEACHER.equals(role) || ADMIN.equals(role);
    }

    public static boolean canUsePersonalCreditAndAppeals(String role) {
        return STUDENT.equals(role) || TEACHER.equals(role);
    }

    public static boolean canOverrideRole(String role, String ownerRole) {
        return (booksDirectly(role) && STUDENT.equals(ownerRole))
                || (ADMIN.equals(role) && TEACHER.equals(ownerRole));
    }

    public static boolean canOverrideTime(Reservation owner, LocalDateTime now, int leadHours) {
        return owner.statusOrNull() == ReservationStatus.APPROVED
                && owner.getStartTime() != null
                && now.isBefore(owner.getStartTime().minusHours(leadHours));
    }
}
