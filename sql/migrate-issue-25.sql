-- 在现有 v2 库执行一次，升级预约管理所需字段。
ALTER TABLE t_reservation ADD COLUMN cancel_actor_id BIGINT DEFAULT NULL
    COMMENT '执行取消或覆盖的用户ID' AFTER cancel_source;

CREATE TABLE t_room_maintenance (
    id          BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    room_id     BIGINT       NOT NULL,
    start_time  DATETIME     NOT NULL,
    end_time    DATETIME     NOT NULL,
    reason      VARCHAR(200) NOT NULL,
    created_by  BIGINT       NOT NULL,
    INDEX idx_maintenance_room_time (room_id, start_time, end_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='会议室计划维护时段';

ALTER TABLE t_appeal ADD COLUMN replacement_reservation_id BIGINT DEFAULT NULL
    COMMENT '复核安排的替代预约ID' AFTER target_id;

CREATE TABLE t_notification (
    id           BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id      BIGINT       NOT NULL,
    title        VARCHAR(100) NOT NULL,
    message      VARCHAR(700) NOT NULL,
    destination  VARCHAR(150) NOT NULL,
    created_at   DATETIME     NOT NULL,
    read_at      DATETIME     DEFAULT NULL,
    INDEX idx_notification_unread (user_id, read_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='站内业务通知';
