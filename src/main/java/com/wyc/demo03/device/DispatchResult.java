package com.wyc.demo03.device;

/**
 * 指令投递结果。
 *
 * <ul>
 *   <li>{@link #ACKED}：设备同步确认成功。</li>
 *   <li>{@link #SENT}：已发布，继续按设备回执结算。</li>
 *   <li>{@link #FAILED}：派发失败。</li>
 *   <li>{@link #SIMULATED}：日志模拟已记录指令。</li>
 * </ul>
 */
public enum DispatchResult {
    ACKED,
    SENT,
    FAILED,
    SIMULATED
}
