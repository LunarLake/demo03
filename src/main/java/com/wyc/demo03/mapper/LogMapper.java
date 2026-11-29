package com.wyc.demo03.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.wyc.demo03.entity.Log;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

/**
 * 访问日志。
 *
 * <p>只保留写入（走 {@code BaseMapper.insert}）、分页读取（走 {@code BaseMapper.selectPage}）
 * 与滚动清理。仪表盘的统计报表已改为读 {@code t_reservation}，
 * 原来那 5 个 {@code countBy*} 统计方法随之删除。
 */
@Mapper
public interface LogMapper extends BaseMapper<Log> {

    /** 7 天滚动清理，返回删除行数。 */
    @Delete("DELETE FROM t_log WHERE `timestamp` < #{before}")
    int deleteBefore(@Param("before") LocalDateTime before);
}
