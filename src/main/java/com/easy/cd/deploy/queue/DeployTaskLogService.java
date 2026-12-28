package com.easy.cd.deploy.queue;

import com.easy.cd.entity.DeployTask;
import com.easy.cd.mapper.DeployTaskMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class DeployTaskLogService {

    private final DeployTaskMapper deployTaskMapper;

    // 任务在入队时已提交，日志必须独立于创建/更新服务的业务事务。
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveCommandLog(Long taskId, String content) {
        DeployTask patch = new DeployTask();
        patch.setId(taskId);
        patch.setCommandLog(content);
        if (deployTaskMapper.updateById(patch) != 1) {
            throw new IllegalStateException("部署任务日志保存失败: taskId=" + taskId);
        }
    }
}
