package com.easy.cd.deploy.queue;

import com.easy.cd.auth.AuthContext;
import com.easy.cd.entity.Environment;
import com.easy.cd.exception.BusinessException;
import com.easy.cd.mapper.EnvironmentMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 列表预览、历史详情和实时订阅遵循相同的环境可见性规则。 */
@Component
@RequiredArgsConstructor
public class TaskLogAccess {
    private final EnvironmentMapper environmentMapper;

    boolean requiresLogin(Long environmentId) {
        Environment environment = environmentId == null ? null : environmentMapper.selectById(environmentId);
        if (environment == null) throw new BusinessException("任务环境不存在");
        return Boolean.TRUE.equals(environment.getNeedLogin());
    }

    public void checkHttp(Long environmentId) {
        if (requiresLogin(environmentId) && AuthContext.getCurrentUser() == null) {
            throw new BusinessException("请先登录后查看部署任务");
        }
    }
}
