package com.easy.cd.deploy.queue;

import com.easy.cd.entity.DeployTask;
import com.easy.cd.mapper.DeployTaskMapper;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeployTaskLogServiceTest {

    @Configuration
    @EnableTransactionManagement
    static class TransactionConfig { }

    @Test
    void commitsLogOnIndependentConnectionBeforeBusinessRollback() throws SQLException {
        DataSource db = mock(DataSource.class);
        Connection business = mock(Connection.class);
        Connection logs = mock(Connection.class);
        when(db.getConnection()).thenReturn(business, logs);
        DeployTaskMapper mapper = mock(DeployTaskMapper.class);
        when(mapper.updateById(any(DeployTask.class))).thenAnswer(call -> {
            assertSame(logs, DataSourceUtils.getConnection(db));
            DeployTask patch = call.getArgument(0);
            assertEquals(41L, patch.getId());
            assertEquals("snapshot", patch.getCommandLog());
            return 1;
        });
        DataSourceTransactionManager manager = new DataSourceTransactionManager(db);
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(DataSourceTransactionManager.class, () -> manager);
            context.registerBean(DeployTaskMapper.class, () -> mapper);
            context.register(TransactionConfig.class, DeployTaskLogService.class);
            context.refresh();
            DeployTaskLogService writer = context.getBean(DeployTaskLogService.class);
            new TransactionTemplate(manager).executeWithoutResult(status -> {
                writer.saveCommandLog(41L, "snapshot");
                assertSame(business, DataSourceUtils.getConnection(db));
                status.setRollbackOnly();
            });
        }
        InOrder order = inOrder(mapper, logs, business);
        order.verify(mapper).updateById(any(DeployTask.class));
        order.verify(logs).commit();
        order.verify(business).rollback();
        verify(logs, never()).rollback();
    }

    @Test
    void missingTaskIsNotTreatedAsSuccessfulPersistence() {
        DeployTaskLogService writer = new DeployTaskLogService(mock(DeployTaskMapper.class));
        assertThrows(IllegalStateException.class, () -> writer.saveCommandLog(41L, "snapshot"));
    }
}
