import { beforeEach, describe, expect, it } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { useScopeStore } from "@/stores/scope";

describe("全局当前节点作用域", () => {
  beforeEach(() => {
    localStorage.clear();
    setActivePinia(createPinia());
  });

  it("默认是「全部主机」，不限制任何列表页", () => {
    const scope = useScopeStore();
    expect(scope.hasActiveHost).toBe(false);
    expect(scope.activeHostId).toBe(null);
    expect(scope.label).toBe("全部主机");
  });

  it("选定主机后持久化，并在确认文案里回显节点与操作对象", () => {
    const scope = useScopeStore();
    scope.setActiveHost({ id: 7, name: "prod-1" });

    expect(scope.hasActiveHost).toBe(true);
    expect(scope.label).toBe("prod-1");
    expect(localStorage.getItem("activeHostId")).toBe("7");
    expect(localStorage.getItem("activeHostName")).toBe("prod-1");

    const prefix = scope.scopePrefix("l4d2_server");
    expect(prefix).toContain("当前节点：prod-1");
    expect(prefix).toContain("操作对象：l4d2_server");
  });

  it("清单为空时回落「全部主机」，不保留幽灵节点", () => {
    const scope = useScopeStore();
    scope.setActiveHost({ id: 3, name: "gone-host" });
    scope.clearActiveHost();

    expect(scope.hasActiveHost).toBe(false);
    expect(scope.label).toBe("全部主机");
    expect(localStorage.getItem("activeHostId")).toBe(null);
  });

  it("未限定节点时确认文案明确说明作用域未限定", () => {
    const scope = useScopeStore();
    expect(scope.scopePrefix("c1")).toContain("全部主机（未限定）");
  });

  it("从 localStorage 恢复上次选择的节点", () => {
    localStorage.setItem("activeHostId", "11");
    localStorage.setItem("activeHostName", "restored");

    setActivePinia(createPinia());
    const scope = useScopeStore();
    expect(scope.activeHostId).toBe(11);
    expect(scope.label).toBe("restored");
  });
});
