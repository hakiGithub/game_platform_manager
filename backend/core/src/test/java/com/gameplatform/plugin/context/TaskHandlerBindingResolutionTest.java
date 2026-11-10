package com.gameplatform.plugin.context;

import com.gameplatform.plugin.task.TaskHandler;
import com.gameplatform.plugin.task.TaskResult;
import com.gameplatform.plugin.task.TaskContext;
import com.gameplatform.plugin.task.TaskSubmitContext;
import com.gameplatform.plugin.task.TaskPayload;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 任务处理器注册来源的合并规则。
 *
 * <p>改造前每个插件必须手写一个 `*TaskHandlerExtension`，把「taskType → handler」
 * 抄一遍（dst / dnf-tw / l4d2 各一份）。本票让宿主按 {@code TaskHandler} bean 类型
 * 自动发现、用 handler 自己的 {@link TaskHandler#getType()} 作为 taskType，
 * 与 {@code InstanceInfoProvider} / {@code ScheduledTaskHandler} 的既有做法对齐。
 *
 * <p>这里锁定合并规则：**显式声明优先，自动发现补漏，同一 taskType 不重复注册**。
 */
class TaskHandlerBindingResolutionTest {

    /** 最小 TaskHandler 实现，只关心 type。 */
    private static TaskHandler handler(String type) {
        return new TaskHandler() {
            @Override
            public String getType() {
                return type;
            }

            @Override
            public String getDisplayName() {
                return type;
            }

            @Override
            public boolean isRetryable() {
                return false;
            }

            @Override
            public long getDefaultTimeoutMs() {
                return 1000;
            }

            @Override
            public TaskResult execute(TaskContext context, TaskPayload payload) {
                return TaskResult.success(Map.of(), "ok");
            }

            @Override
            public void onSubmit(TaskSubmitContext ctx) {
            }
        };
    }

    @Test
    @DisplayName("只有自动发现：按 handler.getType() 建立绑定（零样板注册）")
    void discoveredOnly() {
        Map<String, TaskHandler> resolved = PluginSpringContextFactory.resolveTaskHandlerBindings(
                Map.of(), List.of(handler("backup"), handler("console-query")));

        assertThat(resolved).containsOnlyKeys("backup", "console-query");
    }

    @Test
    @DisplayName("显式声明优先：同一 taskType 不被自动发现覆盖")
    void declaredWinsOverDiscovered() {
        TaskHandler declaredHandler = handler("backup");
        TaskHandler discoveredHandler = handler("backup");

        Map<String, TaskHandler> resolved = PluginSpringContextFactory.resolveTaskHandlerBindings(
                Map.of("backup", declaredHandler), List.of(discoveredHandler));

        assertThat(resolved).containsOnlyKeys("backup");
        assertThat(resolved.get("backup")).isSameAs(declaredHandler);
    }

    @Test
    @DisplayName("两者并存：显式项保留，自动发现的其它 taskType 补上")
    void declaredPlusAdditionalDiscovered() {
        TaskHandler declared = handler("builtin-plugin-install");
        Map<String, TaskHandler> resolved = PluginSpringContextFactory.resolveTaskHandlerBindings(
                Map.of("builtin-plugin-install", declared),
                List.of(handler("map-recognize"), handler("cloud-install")));

        assertThat(resolved).containsKeys("builtin-plugin-install", "map-recognize", "cloud-install");
    }

    @Test
    @DisplayName("显式声明的别名不会与自动发现冲突（同一 handler 两个 taskType）")
    void explicitAliasesSurvive() {
        // l4d2 的真实场景：单装与批装共用同一 Handler 实例，注册两个 taskType
        TaskHandler shared = handler("builtin-plugin-install");
        Map<String, TaskHandler> resolved = PluginSpringContextFactory.resolveTaskHandlerBindings(
                Map.of("builtin-plugin-install", shared, "builtin-plugin-batch-install", shared),
                List.of(shared));

        assertThat(resolved).containsOnlyKeys("builtin-plugin-install", "builtin-plugin-batch-install");
    }

    @Test
    @DisplayName("空 / 空白 / null taskType 被忽略，不产生非法绑定")
    void invalidTypesIgnored() {
        Map<String, TaskHandler> resolved = PluginSpringContextFactory.resolveTaskHandlerBindings(
                null, List.of(handler(null), handler(""), handler("  "), handler("valid")));

        assertThat(resolved).containsOnlyKeys("valid");
    }

    @Test
    @DisplayName("null handler 被忽略（不会注册空实现）")
    void nullHandlerIgnored() {
        java.util.LinkedHashMap<String, TaskHandler> declared = new java.util.LinkedHashMap<>();
        declared.put("broken", null);
        declared.put("good", handler("good"));

        Map<String, TaskHandler> resolved = PluginSpringContextFactory.resolveTaskHandlerBindings(
                declared, List.of());

        assertThat(resolved).containsOnlyKeys("good");
    }

    @Test
    @DisplayName("getType 抛异常时该 handler 被跳过，不影响其它")
    void throwingTypeIsSkipped() {
        TaskHandler broken = new TaskHandler() {
            @Override
            public String getType() {
                throw new IllegalStateException("boom");
            }
            @Override public String getDisplayName() { return "broken"; }
            @Override public boolean isRetryable() { return false; }
            @Override public long getDefaultTimeoutMs() { return 1000; }
            @Override public TaskResult execute(TaskContext c, TaskPayload p) { return null; }
        };

        Map<String, TaskHandler> resolved = PluginSpringContextFactory.resolveTaskHandlerBindings(
                Map.of(), List.of(broken, handler("works")));

        assertThat(resolved).containsOnlyKeys("works");
    }

    @Test
    @DisplayName("全空输入返回空绑定（插件无任务时不影响加载）")
    void emptyInputs() {
        assertThat(PluginSpringContextFactory.resolveTaskHandlerBindings(null, null)).isEmpty();
        assertThat(PluginSpringContextFactory.resolveTaskHandlerBindings(Map.of(), List.of())).isEmpty();
    }
}
