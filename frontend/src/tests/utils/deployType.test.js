import { describe, expect, it } from "vitest";
import {
  DEPLOY_TYPE,
  allDeployTypes,
  entryOf,
  isAdoptable,
  isDockerLike,
  labelOf,
  normalise,
  shortOf,
  tagOf,
} from "@/utils/deployType";

/**
 * 部署方式词汇表（ADR-0010 决策 6 / ADR-0023）的唯一前端所有者。
 *
 * 这组用例锁住三件事：
 * 1. 闭集只有 4 种，native 被折叠而非新增
 * 2. isDockerLike 与后端 DeploymentAccess.isDockerDeploy 同义
 * 3. isAdoptable 与后端 ADOPTABLE_DEPLOY_TYPES 同义
 */
describe("deployType", () => {
  const ALL = [
    DEPLOY_TYPE.DOCKER,
    DEPLOY_TYPE.DOCKER_COMPOSE,
    DEPLOY_TYPE.LINUX_GSM_DOCKER,
    DEPLOY_TYPE.LINUX_GSM,
  ];

  it("闭集恰好 4 种，且不含 native", () => {
    expect(allDeployTypes().map((e) => e.type).sort()).toEqual([...ALL].sort());
    expect(allDeployTypes().some((e) => e.type === "native")).toBe(false);
  });

  it("allDeployTypes 返回副本，调用方改不坏内部表", () => {
    const first = allDeployTypes();
    first[0].label = "TAMPERED";
    first.pop();
    expect(allDeployTypes()).toHaveLength(4);
    expect(allDeployTypes()[0].label).not.toBe("TAMPERED");
  });

  it("native / null / 空 都归一为 linuxgsm（后端同义）", () => {
    expect(normalise("native")).toBe(DEPLOY_TYPE.LINUX_GSM);
    expect(normalise(null)).toBe(DEPLOY_TYPE.LINUX_GSM);
    expect(normalise(undefined)).toBe(DEPLOY_TYPE.LINUX_GSM);
    expect(normalise("")).toBe(DEPLOY_TYPE.LINUX_GSM);
    // 已在闭集内的值原样返回
    expect(normalise(DEPLOY_TYPE.DOCKER_COMPOSE)).toBe(
      DEPLOY_TYPE.DOCKER_COMPOSE,
    );
  });

  it("isDockerLike 对全组合的裁决与后端一致", () => {
    expect(isDockerLike(DEPLOY_TYPE.DOCKER)).toBe(true);
    expect(isDockerLike(DEPLOY_TYPE.DOCKER_COMPOSE)).toBe(true);
    expect(isDockerLike(DEPLOY_TYPE.LINUX_GSM_DOCKER)).toBe(true);
    expect(isDockerLike(DEPLOY_TYPE.LINUX_GSM)).toBe(false);
    // native 是 linuxgsm 别名 → 非 docker 类
    expect(isDockerLike("native")).toBe(false);
    expect(isDockerLike(null)).toBe(false);
    expect(isDockerLike("unknown-type")).toBe(false);
  });

  it("isAdoptable 对全组合的裁决与后端 ADOPTABLE_DEPLOY_TYPES 一致", () => {
    expect(isAdoptable(DEPLOY_TYPE.DOCKER)).toBe(true);
    expect(isAdoptable(DEPLOY_TYPE.DOCKER_COMPOSE)).toBe(true);
    expect(isAdoptable(DEPLOY_TYPE.LINUX_GSM_DOCKER)).toBe(true);
    // 宿主进程部署没有独立容器可认领
    expect(isAdoptable(DEPLOY_TYPE.LINUX_GSM)).toBe(false);
    expect(isAdoptable("unknown-type")).toBe(false);
  });

  it("三种历史显示名统一为一种（不再有 '部署' 后缀漂移）", () => {
    // 改造前：detail.vue 显示 "LinuxGSM Docker 部署"、game/index.vue 显示
    // "LinuxGSM Docker"、header 显示 "LGSM Docker"。现在 label 唯一，short 仅作缩略。
    expect(labelOf(DEPLOY_TYPE.LINUX_GSM_DOCKER)).toBe("LinuxGSM Docker");
    expect(shortOf(DEPLOY_TYPE.LINUX_GSM_DOCKER)).toBe("LGSM Docker");
    expect(tagOf(DEPLOY_TYPE.LINUX_GSM_DOCKER)).toBe("danger");
  });

  it("未知类型有稳定回退，不抛异常", () => {
    expect(labelOf("minecraft-modpack")).toBe("minecraft-modpack");
    expect(labelOf(null)).toBe("-");
    expect(labelOf("")).toBe("-");
    expect(tagOf("minecraft-modpack")).toBe("info");
    expect(shortOf(null)).toBe("-");
    expect(entryOf("minecraft-modpack")).toBeUndefined();
  });

  it("每一项的能力列完整（表结构契约）", () => {
    for (const entry of allDeployTypes()) {
      expect(entry.type).toBeTruthy();
      expect(entry.label).toBeTruthy();
      expect(entry.short).toBeTruthy();
      expect(entry.tag).toBeTruthy();
      expect(typeof entry.adoptable).toBe("boolean");
    }
  });
});
