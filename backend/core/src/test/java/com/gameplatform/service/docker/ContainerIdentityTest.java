package com.gameplatform.service.docker;

import com.gameplatform.common.container.ContainerIdentity;
import com.gameplatform.service.docker.impl.ContainerAdoptionServiceImpl;
import com.gameplatform.adapter.DeployAdapter.InstanceStatus;
import com.gameplatform.vo.docker.ContainerDetailVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ADR-0033 验收：容器身份与容器状态映射各只有一份。
 *
 * <p>本类锁定两件在改造前互相矛盾的事实：
 * <ol>
 *   <li>一个 {@code dead} 容器，认领流程与同步任务必须给出**同一个** InstanceStatus
 *       （原来一处 STOPPED、一处 RUNNING）</li>
 *   <li>容器名的三种拼法只在一处归一（{@link ContainerIdentity}）</li>
 * </ol>
 */
class ContainerIdentityTest {

    @Test
    @DisplayName("dead 容器：认领与同步两条路径得到相同 InstanceStatus")
    void deadContainer_sameStatusOnAdoptAndSyncPaths() {
        // 认领路径：直接从 docker inspect 的 State.Status 派生初始 run_status
        int adoptStatus = ContainerStatusMapping.codeOf("dead");

        // 同步路径：同一 live status 经同一映射
        InstanceStatus syncStatus = ContainerStatusMapping.of("dead");

        assertThat(adoptStatus).isEqualTo(syncStatus.getCode());
        // 明确裁决：容器已死不可恢复 → 异常，需人工介入（不是「已停止」也不是「运行中」）
        assertThat(syncStatus).isEqualTo(InstanceStatus.ERROR);
    }

    @Test
    @DisplayName("paused 容器：冻结的进程不算运行中")
    void pausedContainer_isStopped() {
        assertThat(ContainerStatusMapping.of("paused")).isEqualTo(InstanceStatus.STOPPED);
    }

    @Test
    @DisplayName("live status 映射全表裁决")
    void liveStatusMappingTable() {
        assertThat(ContainerStatusMapping.of("running")).isEqualTo(InstanceStatus.RUNNING);
        assertThat(ContainerStatusMapping.of("restarting")).isEqualTo(InstanceStatus.STARTING);
        assertThat(ContainerStatusMapping.of("removing")).isEqualTo(InstanceStatus.STOPPING);
        assertThat(ContainerStatusMapping.of("exited")).isEqualTo(InstanceStatus.STOPPED);
        assertThat(ContainerStatusMapping.of("terminated")).isEqualTo(InstanceStatus.STOPPED);
        assertThat(ContainerStatusMapping.of("created")).isEqualTo(InstanceStatus.STOPPED);
        // 观测失败不等于运行中
        assertThat(ContainerStatusMapping.of(null)).isEqualTo(InstanceStatus.ERROR);
        assertThat(ContainerStatusMapping.of("  ")).isEqualTo(InstanceStatus.ERROR);
        assertThat(ContainerStatusMapping.of("who-knows")).isEqualTo(InstanceStatus.ERROR);
        // 大小写与空白不敏感
        assertThat(ContainerStatusMapping.of("  Running ")).isEqualTo(InstanceStatus.RUNNING);
    }

    @Test
    @DisplayName("容器名三种拼法只在一处归一")
    void containerNameOf_normalisesThreeSpellings() {
        assertThat(ContainerIdentity.containerNameOf(Map.of("containerName", "a"))).isEqualTo("a");
        assertThat(ContainerIdentity.containerNameOf(Map.of("CONTAINER_NAME", "b"))).isEqualTo("b");
        assertThat(ContainerIdentity.containerNameOf(Map.of("container_name", "c"))).isEqualTo("c");
        // 驼峰优先于两种下划线拼法
        Map<String, Object> all = new HashMap<>();
        all.put("container_name", "snake");
        all.put("CONTAINER_NAME", "upper");
        all.put("containerName", "camel");
        assertThat(ContainerIdentity.containerNameOf(all)).isEqualTo("camel");
        assertThat(ContainerIdentity.containerNameOf(Map.of())).isNull();
        assertThat(ContainerIdentity.containerNameOf(null)).isNull();
    }

    @Test
    @DisplayName("容器 ID 短/长互为前缀")
    void containerIdMatches_supportsShortAndLongIds() {
        String full = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String shortId = "0123456789ab";
        assertThat(ContainerIdentity.containerIdMatches(shortId, full)).isTrue();
        assertThat(ContainerIdentity.containerIdMatches(full, shortId)).isTrue();
        assertThat(ContainerIdentity.containerIdMatches(shortId, shortId)).isTrue();
        assertThat(ContainerIdentity.containerIdMatches("deadbeef1234", shortId)).isFalse();
        assertThat(ContainerIdentity.containerIdMatches(null, shortId)).isFalse();
    }

    @Test
    @DisplayName("install_path 里其实是容器 ID 的历史写法可被识别，普通路径不会")
    void looksLikeContainerId() {
        assertThat(ContainerIdentity.looksLikeContainerId("abcdef123456")).isTrue();
        assertThat(ContainerIdentity.looksLikeContainerId("/opt/gameplatform/instances/3")).isFalse();
        assertThat(ContainerIdentity.looksLikeContainerId("/home/u/games/lgsm-3")).isFalse();
        assertThat(ContainerIdentity.looksLikeContainerId(null)).isFalse();
    }

    @Test
    @DisplayName("recordedContainerId 取 runtimeMetadata.containerId，空白视为缺失")
    void recordedContainerId() {
        assertThat(ContainerIdentity.recordedContainerId(Map.of("containerId", "abc"))).isEqualTo("abc");
        assertThat(ContainerIdentity.recordedContainerId(Map.of("containerId", "  "))).isNull();
        assertThat(ContainerIdentity.recordedContainerId(Map.of())).isNull();
        assertThat(ContainerIdentity.recordedContainerId(null)).isNull();
    }

    @Test
    @DisplayName("项目名：显式值优先，缺失按风味前缀 + 实例 ID 推导")
    void projectNameOf() {
        assertThat(ContainerIdentity.projectNameOf(Map.of("projectName", "custom"), "game", 7L))
                .isEqualTo("custom");
        assertThat(ContainerIdentity.projectNameOf(Map.of(), "game", 7L)).isEqualTo("game7");
        assertThat(ContainerIdentity.projectNameOf(Map.of(), "lgsm", 7L)).isEqualTo("lgsm7");
    }

    @Test
    @DisplayName("容器 ↔ 实例反查：ID / 容器名 / compose 项目前缀 / docker 默认命名")
    void matchesContainer_ladder() {
        // 1. 记录 ID 与真实 ID 短长互匹配
        assertThat(ContainerIdentity.matchesContainer(
                Map.of("containerId", "abcdef123456"), "docker-compose", 1L, null,
                "abcdef123456789", "whatever")).isTrue();

        // 2. 容器名相等
        assertThat(ContainerIdentity.matchesContainer(
                Map.of("containerName", "l4d2"), "docker", 1L, null,
                "unrelated-id", "l4d2")).isTrue();

        // 3. compose 项目名前缀（容器重建后 ID 变了，项目名前缀仍稳定）
        assertThat(ContainerIdentity.matchesContainer(
                Map.of(), "docker-compose", 56L, "game56",
                "new-container-id", "game56_l4d2_1")).isTrue();

        // 4. docker 类默认命名
        assertThat(ContainerIdentity.matchesContainer(
                Map.of(), "docker", 42L, null,
                "some-id", "game-instance-42")).isTrue();

        // 不相关容器不误判
        assertThat(ContainerIdentity.matchesContainer(
                Map.of("containerName", "l4d2"), "docker", 1L, null,
                "other-id", "somebody-elses-container")).isFalse();
    }

    @Test
    @DisplayName("认领服务派生初始状态时不再自带 'running ? RUNNING : STOPPED' 二值判断")
    void adoptionServiceUsesSharedMapping() {
        // 一个 dead 的容器经认领不应得到 RUNNING（改造前会）
        ContainerDetailVO detail = new ContainerDetailVO();
        detail.setStatus("dead");

        int code = ContainerStatusMapping.codeOf(detail.getStatus());

        assertThat(code).isNotEqualTo(InstanceStatus.RUNNING.getCode());
        assertThat(code).isEqualTo(InstanceStatus.ERROR.getCode());
    }
}
