package com.wyc.demo03.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.wyc.demo03.entity.Log;
import com.wyc.demo03.mapper.LogMapper;
import com.wyc.demo03.service.LogService;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

@Service
public class LogServiceImpl extends ServiceImpl<LogMapper, Log> implements LogService {

    @Override
    @Async
    public void saveAsync(Log log) {
        super.save(log);
    }
}
