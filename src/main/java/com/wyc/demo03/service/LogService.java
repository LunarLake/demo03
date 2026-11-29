package com.wyc.demo03.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.wyc.demo03.entity.Log;

public interface LogService extends IService<Log> {

    /** 记录日志，异步执行。 */
    void saveAsync(Log log);
}
