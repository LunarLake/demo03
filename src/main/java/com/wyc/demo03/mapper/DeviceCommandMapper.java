package com.wyc.demo03.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wyc.demo03.entity.DeviceCommand;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface DeviceCommandMapper extends BaseMapper<DeviceCommand> {

    @Select("SELECT * FROM t_device_command WHERE msg_id = #{msgId}")
    DeviceCommand findByMsgId(@Param("msgId") String msgId);

    /** 仅抢占尚未到期的 PENDING 指令。先置 SENT 才能接收设备回执。 */
    @Update("UPDATE t_device_command SET status = 'SENT' "
            + "WHERE msg_id = #{msgId} AND status = 'PENDING' AND expires_at > #{now}")
    int markSent(@Param("msgId") String msgId, @Param("now") LocalDateTime now);

    /** 只处理归属设备的首条回执。超时后保留回执时间和结果码，状态仍为 EXPIRED。 */
    @Update("UPDATE t_device_command "
            + "SET status = CASE WHEN status = 'EXPIRED' OR expires_at <= #{ackedAt} THEN 'EXPIRED' ELSE #{status} END, "
            + "result_code = #{resultCode}, acked_at = #{ackedAt} "
            + "WHERE msg_id = #{msgId} AND device_id = #{deviceId} AND acked_at IS NULL "
            + "AND (status = 'SENT' OR (status = 'EXPIRED' AND result_code IS NULL))")
    int ackFromDevice(@Param("msgId") String msgId,
                      @Param("status") String status,
                      @Param("resultCode") String resultCode,
                      @Param("ackedAt") LocalDateTime ackedAt,
                      @Param("deviceId") Long deviceId);

    /** 同步确认、模拟记录或本地派发失败，只结算有效期内仍为 SENT 的指令。 */
    @Update("UPDATE t_device_command SET status = #{status}, result_code = #{resultCode}, "
            + "acked_at = CASE WHEN #{status} = 'ACKED' THEN #{now} ELSE NULL END "
            + "WHERE msg_id = #{msgId} AND status = 'SENT' AND expires_at > #{now}")
    int ack(@Param("msgId") String msgId,
            @Param("status") String status,
            @Param("resultCode") String resultCode,
            @Param("now") LocalDateTime now);

    /**
     * 超时的指令置为 EXPIRED。
     *
     * <p>PENDING 也要一起过期：入库了但一直没投递出去（例如设备离线）的指令，
     * 过了有效期同样不能再被执行，否则设备一上线就会把陈旧的开锁指令补执行掉。
     */
    @Update("UPDATE t_device_command "
            + "SET result_code = CASE WHEN status = 'PENDING' THEN 'NOT_SENT' ELSE result_code END, "
            + "status = 'EXPIRED' WHERE status IN ('PENDING', 'SENT') AND expires_at <= #{now}")
    int expireOverdue(@Param("now") LocalDateTime now);

    String COMMAND_HISTORY_COLUMNS = "id, msg_id, device_id, reservation_id, cmd_type, payload, "
            + "CASE WHEN status IN ('PENDING', 'SENT') AND expires_at <= #{now} "
            + "THEN 'EXPIRED' ELSE status END AS status, issued_at, expires_at, acked_at, "
            + "CASE WHEN status = 'PENDING' AND expires_at <= #{now} THEN 'NOT_SENT' "
            + "ELSE result_code END AS result_code, retry_count";

    /** 某预约的指令记录，按读取时刻展示有效状态。 */
    @Select("SELECT " + COMMAND_HISTORY_COLUMNS + " FROM t_device_command "
            + "WHERE reservation_id = #{reservationId} ORDER BY issued_at DESC, id DESC")
    List<DeviceCommand> findByReservationId(@Param("reservationId") Long reservationId,
                                            @Param("now") LocalDateTime now);

    /** 某设备最近的指令，用于设备管理页。 */
    @Select("SELECT " + COMMAND_HISTORY_COLUMNS + " FROM t_device_command "
            + "WHERE device_id = #{deviceId} ORDER BY issued_at DESC, id DESC LIMIT #{limit}")
    List<DeviceCommand> findRecentByDevice(@Param("deviceId") Long deviceId,
                                          @Param("limit") int limit,
                                          @Param("now") LocalDateTime now);
}
