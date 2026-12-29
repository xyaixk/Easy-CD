package com.easy.cd.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.easy.cd.entity.DeployTask;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface DeployTaskMapper extends BaseMapper<DeployTask> {

    @Select("SELECT environment_id FROM deploy_task WHERE id = #{taskId}")
    Long selectEnvironmentId(Long taskId);

    // 日志过大或连接恢复后只补写终态，保留已提交的日志及其他进程已确认的终态。
    @Update("UPDATE deploy_task SET status = #{status}, finished_time = #{finishedTime}, error_msg = #{errorMsg} "
            + "WHERE id = #{id} AND status IN ('PENDING', 'RUNNING')")
    int finishActiveTask(DeployTask task);
}
