package com.wyc.demo03.service.impl;

import com.wyc.demo03.config.DoorProperties;
import com.wyc.demo03.device.DispatchResult;
import com.wyc.demo03.device.DoorController;
import com.wyc.demo03.entity.Device;
import com.wyc.demo03.entity.DeviceCommand;
import com.wyc.demo03.mapper.DeviceMapper;
import com.wyc.demo03.service.DeviceAdminService;
import com.wyc.demo03.service.DeviceCommandService;
import com.wyc.demo03.service.DeviceCommandService.CommandOutcome;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeviceAdminServiceTest {

    @Mock private DeviceMapper deviceMapper;
    @Mock private DeviceCommandService deviceCommandService;
    @Mock private DoorController doorController;

    @ParameterizedTest
    @CsvSource({
            "SIMULATED, SIMULATED, LOG_SIMULATED, true, 日志模拟通道记录",
            "SENT, SENT, , true, 等待设备回执",
            "SENT, ACKED, OK, true, 已确认执行",
            "SENT, FAILED, ERR_BUSY, false, ERR_BUSY",
            "FAILED, FAILED, DISPATCH_FAILED, false, 指令下发失败"
    })
    void testUnlockReportsActualOutcome(DispatchResult dispatch, String status, String code,
                                        boolean ok, String message) {
        DoorProperties properties = new DoorProperties();
        DeviceAdminService service = new DeviceAdminService(deviceMapper, deviceCommandService,
                doorController, properties);
        Device device = new Device();
        device.setId(3L);
        DeviceCommand command = new DeviceCommand();
        command.setMsgId("test-unlock");
        when(deviceMapper.selectById(3L)).thenReturn(device);
        when(doorController.reachable(device)).thenReturn(true);
        when(deviceCommandService.issue(3L, null, DeviceCommand.Type.UNLOCK,
                "reason=ADMIN_TEST;pulseMs=1000", properties.getTtlSeconds())).thenReturn(command);
        when(deviceCommandService.markSent(command.getMsgId())).thenReturn(true);
        when(doorController.dispatch(device, command)).thenReturn(dispatch);
        when(deviceCommandService.settleDispatch(command.getMsgId(), dispatch))
                .thenReturn(new CommandOutcome(status, code));

        var result = service.testUnlock(3L);

        assertEquals(ok, result.ok());
        assertTrue(result.message().contains(message));
    }
}
