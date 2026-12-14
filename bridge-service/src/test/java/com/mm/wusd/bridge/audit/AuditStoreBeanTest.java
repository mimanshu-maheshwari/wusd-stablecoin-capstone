package com.mm.wusd.bridge.audit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;

import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.annotation.PersistenceExceptionTranslationPostProcessor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Map;

class AuditStoreBeanTest {

  @Test
  void auditStoreSupportsSpringRepositoryProxy() {

    try (var context = new AnnotationConfigApplicationContext()) {

      context.getEnvironment()
          .getPropertySources()
          .addFirst(new MapPropertySource(
              "audit-test",
              Map.of(
                  "wusd.audit.enabled",
                  "true")));

      context.registerBean(
          PersistenceExceptionTranslationPostProcessor.class,
          () -> {
            var processor = new PersistenceExceptionTranslationPostProcessor();

            processor.setProxyTargetClass(true);

            return processor;
          });

      context.registerBean(
          JdbcTemplate.class,
          () -> mock(JdbcTemplate.class));

      context.registerBean(
          PlatformTransactionManager.class,
          () -> mock(
              PlatformTransactionManager.class));

      context.register(AuditStore.class);

      context.refresh();

      AuditStore store = context.getBean(AuditStore.class);

      assertNotNull(store);

      assertTrue(
          AopUtils.isCglibProxy(store));
    }
  }
}
