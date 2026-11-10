package com.gameplatform.adapter;

import com.gameplatform.adapter.DeployAdapter.DeployType;
import com.gameplatform.deploy.DeploymentAccess;
import com.gameplatform.mapper.HostMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 部署方式能力表（ADR-0010 决策 6 / ADR-0023）的唯一所有者。
 *
 * <p>改造前「是不是 docker 类」这条判断在 9 个后端文件里各写一遍字符串比较，
 * 已漂出三份显示名与一处集合大小不一致（前端只知道 4 种，`game/index.vue` 却列 5 种）。
 * 现在能力归 {@link DeployType} 枚举本身，本类锁定它。
 */
class DeployTypeCapabilityTest {

    private DeploymentAccess deploymentAccess() {
        return new DeploymentAccess(mock(HostMapper.class));
    }

    @Test
    @DisplayName("闭集恰好 4 种，与前端 utils/deployType.js 一一对应")
    void closedSetHasFourTypes() {
        assertThat(DeployType.values()).hasSize(4);
        assertThat(DeployType.values())
                .extracting(DeployType::getCode)
                .containsExactlyInAnyOrder("linuxgsm", "docker", "docker-compose", "linuxgsm-docker");
    }

    @Test
    @DisplayName("isDockerLike 全组合裁决")
    void dockerLikeCombinations() {
        assertThat(DeployType.DOCKER.isDockerLike()).isTrue();
        assertThat(DeployType.DOCKER_COMPOSE.isDockerLike()).isTrue();
        assertThat(DeployType.LINUX_GSM_DOCKER.isDockerLike()).isTrue();
        assertThat(DeployType.LINUX_GSM.isDockerLike()).isFalse();
    }

    @Test
    @DisplayName("isAdoptable 恰好等于 docker 类（认领的本质是接管容器，ADR-0023）")
    void adoptableEqualsDockerLike() {
        for (DeployType type : DeployType.values()) {
            assertThat(type.isAdoptable())
                    .as("adoptable 应与 dockerLike 同义: %s", type)
                    .isEqualTo(type.isDockerLike());
        }
    }

    @Test
    @DisplayName("supportsComposeVariables 只对两种 compose 风味为真")
    void composeVariablesOnlyForComposeFlavours() {
        assertThat(DeployType.DOCKER_COMPOSE.supportsComposeVariables()).isTrue();
        assertThat(DeployType.LINUX_GSM_DOCKER.supportsComposeVariables()).isTrue();
        assertThat(DeployType.DOCKER.supportsComposeVariables()).isFalse();
        assertThat(DeployType.LINUX_GSM.supportsComposeVariables()).isFalse();
    }

    @Test
    @DisplayName("DeploymentAccess 的判定委托枚举，两者不会再次分叉")
    void deploymentAccessDelegatesToEnum() {
        DeploymentAccess access = deploymentAccess();
        for (DeployType type : DeployType.values()) {
            assertThat(access.isDockerDeploy(type.getCode()))
                    .as("DeploymentAccess.isDockerDeploy 与枚举不一致: %s", type)
                    .isEqualTo(type.isDockerLike());
            assertThat(access.isNativeDeploy(type.getCode()))
                    .as("isNativeDeploy 应为 isDockerDeploy 的补集: %s", type)
                    .isEqualTo(!type.isDockerLike());
            assertThat(access.supportsComposeVariables(type.getCode()))
                    .as("supportsComposeVariables 不一致: %s", type)
                    .isEqualTo(type.supportsComposeVariables());
        }
    }

    @Test
    @DisplayName("native / null / 空串归一为 linuxgsm（历史别名不构成第五种类型）")
    void legacyAliasesNormaliseToLinuxGsm() {
        DeploymentAccess access = deploymentAccess();
        assertThat(access.classify("native")).isEqualTo(DeployType.LINUX_GSM);
        assertThat(access.classify(null)).isEqualTo(DeployType.LINUX_GSM);
        assertThat(access.classify("")).isEqualTo(DeployType.LINUX_GSM);
        assertThat(access.classify("  ")).isEqualTo(DeployType.LINUX_GSM);
        // native 归一后不是 docker 类
        assertThat(access.isDockerDeploy("native")).isFalse();
        assertThat(access.isNativeDeploy("native")).isTrue();
    }
}
