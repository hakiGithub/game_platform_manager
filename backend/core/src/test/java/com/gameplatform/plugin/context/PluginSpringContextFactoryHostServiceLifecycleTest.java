package com.gameplatform.plugin.context;

import jakarta.annotation.PreDestroy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("插件子容器宿主服务生命周期")
class PluginSpringContextFactoryHostServiceLifecycleTest {

    static class HostService {
        final AtomicInteger destroyed = new AtomicInteger();

        @PreDestroy
        void destroy() {
            destroyed.incrementAndGet();
        }
    }

    @Test
    @DisplayName("关闭插件子容器不得销毁主容器拥有的宿主服务")
    void closingChildContextMustNotDestroyHostOwnedService() {
        HostService hostService = new HostService();
        HostService other = new HostService();

        try (AnnotationConfigApplicationContext parent = new AnnotationConfigApplicationContext()) {
            parent.registerBean("hostService", HostService.class, () -> hostService, bd -> bd.setPrimary(false));
            parent.registerBean("otherHostService", HostService.class, () -> other, bd -> { });
            parent.refresh();

            AnnotationConfigApplicationContext child = new AnnotationConfigApplicationContext();
            child.setParent(parent);
            PluginSpringContextFactory.registerHostService(child, "pluginHostService", HostService.class, hostService);
            child.refresh();

            assertThat(child.getBean(HostService.class)).isSameAs(hostService);

            child.close();

            assertThat(hostService.destroyed).hasValue(0);
        }

        assertThat(hostService.destroyed).hasValue(1);
    }
}
