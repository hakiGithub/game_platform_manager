package com.gameplatform.service.docker;

import com.gameplatform.adapter.DeployAdapter.InstanceStatus;

/**
 * 「容器 live 状态 → 实例状态」的唯一映射。
 *
 * <p>这条规则原来住在两处，且已经分叉成互相矛盾的两份：
 * <table border="1">
 *   <caption>改造前的两处判定</caption>
 *   <tr><th>live status</th><th>{@code DockerInstanceSyncStrategy}</th><th>{@code ContainerAdoptionServiceImpl}</th></tr>
 *   <tr><td>paused</td><td>RUNNING</td><td>STOPPED</td></tr>
 *   <tr><td>dead</td><td>STOPPED</td><td>RUNNING</td></tr>
 * </table>
 * 即：一个 {@code dead} 的容器，同步任务认为「已停止」，认领流程认为「运行中」；
 * 认领一个已死的容器会得到 RUNNING 状态。
 *
 * <p>本类给出唯一裁决。与 {@link com.gameplatform.common.container.ContainerIdentity}
 * （「容器是谁」）同记于 ADR-0033。
 */
public final class ContainerStatusMapping {

    private ContainerStatusMapping() {
    }

    /**
     * 容器 live 状态 → 实例状态。**全仓库唯一一份映射**。
     *
     * <p>裁决：
     * <table border="1">
     *   <caption>裁决表</caption>
     *   <tr><th>live status</th><th>InstanceStatus</th><th>理由</th></tr>
     *   <tr><td>running</td><td>RUNNING</td><td>—</td></tr>
     *   <tr><td>restarting</td><td>STARTING</td><td>重启中尚未可服务</td></tr>
     *   <tr><td>removing</td><td>STOPPING</td><td>—</td></tr>
     *   <tr><td>paused</td><td><b>STOPPED</b></td><td>进程被冻结、游戏不可服务。原同步判定 RUNNING 是错的</td></tr>
     *   <tr><td>exited / terminated / created</td><td>STOPPED</td><td>—</td></tr>
     *   <tr><td>dead</td><td><b>ERROR</b></td><td>容器已死且不可恢复，需人工介入；与「用户主动停止」区分。
     *       原认领判定 RUNNING 是错的，原同步判定 STOPPED 抹掉了故障</td></tr>
     *   <tr><td>null / 空 / 未知</td><td>ERROR</td><td>观测失败 ≠ 运行中</td></tr>
     * </table>
     *
     * @param liveStatus {@code docker inspect -f '{{.State.Status}}'} 的输出
     * @return 实例状态；永不返回 null
     */
    public static InstanceStatus of(String liveStatus) {
        if (liveStatus == null || liveStatus.isBlank()) {
            return InstanceStatus.ERROR;
        }
        return switch (liveStatus.trim().toLowerCase()) {
            case "running" -> InstanceStatus.RUNNING;
            case "restarting" -> InstanceStatus.STARTING;
            case "removing" -> InstanceStatus.STOPPING;
            // paused：进程被冻结、游戏不可服务 → 视为已停止
            case "paused" -> InstanceStatus.STOPPED;
            // dead：容器已死且不可恢复 → 异常（需人工介入），不是「用户已停止」
            case "dead" -> InstanceStatus.ERROR;
            case "exited", "terminated", "created" -> InstanceStatus.STOPPED;
            default -> InstanceStatus.ERROR;
        };
    }

    /**
     * 便捷重载：直接拿实例状态码。
     *
     * @param liveStatus 容器 live 状态
     * @return {@link InstanceStatus#getCode()}
     */
    public static int codeOf(String liveStatus) {
        return of(liveStatus).getCode();
    }
}
