import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount } from "@vue/test-utils";
import { ref, nextTick } from "vue";
import { usePolling } from "@/composables/usePolling";

/**
 * usePolling 单测（ADR-0030）
 *
 * 断言的是 module 的不变量，而非实现细节：
 *   - 门控是唯一真值源（翻真起表 / 翻假停表）
 *   - 至多一个在途请求（慢接口不堆叠）
 *   - 手动 refresh 不重排节拍
 *   - 卸载后不再排下一轮
 */
describe("usePolling", () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  /**
   * 在组件上下文里挂载 composable（onBeforeUnmount 需要 setup 作用域）。
   * 返回当前 composable 的返回值句柄。
   */
  const mountPolling = (fetcher, options) => {
    let api = null;
    const wrapper = mount({
      template: "<div />",
      setup() {
        api = usePolling(fetcher, options);
      },
    });
    return { wrapper, get api() { return api; } };
  };

  /** 让已 resolve 的 promise 链跑完 */
  const flush = () => vi.advanceTimersByTimeAsync(0);

  describe("起停", () => {
    it("enabled 恒真时按 intervalMs 周期拉取", async () => {
      const fetcher = vi.fn().mockResolvedValue(undefined);
      mountPolling(fetcher, { intervalMs: 1000 });

      expect(fetcher).not.toHaveBeenCalled(); // 默认 immediate:false

      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(1);

      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(2);

      await vi.advanceTimersByTimeAsync(3000);
      expect(fetcher).toHaveBeenCalledTimes(5);
    });

    it("immediate 为真时启动即拉一次", async () => {
      const fetcher = vi.fn().mockResolvedValue(undefined);
      mountPolling(fetcher, { intervalMs: 1000, immediate: true });

      await flush();
      expect(fetcher).toHaveBeenCalledTimes(1);

      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(2);
    });

    it("isPolling 反映定时器是否在跑", async () => {
      const on = ref(true);
      const fetcher = vi.fn().mockResolvedValue(undefined);
      const { api } = mountPolling(fetcher, {
        intervalMs: 1000,
        enabled: () => on.value,
      });

      expect(api.isPolling.value).toBe(true);
      on.value = false;
      await nextTick();
      expect(api.isPolling.value).toBe(false);
    });
  });

  describe("门控（enabled 是唯一真值源）", () => {
    it("翻假即停表，不再拉取", async () => {
      const on = ref(true);
      const fetcher = vi.fn().mockResolvedValue(undefined);
      mountPolling(fetcher, { intervalMs: 1000, enabled: () => on.value });

      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(1);

      on.value = false;
      await nextTick();

      await vi.advanceTimersByTimeAsync(5000);
      expect(fetcher).toHaveBeenCalledTimes(1); // 停表后一次都不拉
    });

    it("翻真即起表，恢复轮询（instance/index 自停后恢复的修复点）", async () => {
      const on = ref(false);
      const fetcher = vi.fn().mockResolvedValue(undefined);
      mountPolling(fetcher, { intervalMs: 1000, enabled: () => on.value });

      await vi.advanceTimersByTimeAsync(5000);
      expect(fetcher).not.toHaveBeenCalled(); // 初始为假，从未起表

      on.value = true;
      await nextTick();

      // 起表 ≠ 拉取：首批数据等下一个 tick
      expect(fetcher).not.toHaveBeenCalled();
      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(1);
    });

    it("翻真一次只起一个定时器（反复翻真不叠加）", async () => {
      const on = ref(false);
      const fetcher = vi.fn().mockResolvedValue(undefined);
      mountPolling(fetcher, { intervalMs: 1000, enabled: () => on.value });

      on.value = true;
      await nextTick();
      on.value = false;
      await nextTick();
      on.value = true;
      await nextTick();

      await vi.advanceTimersByTimeAsync(2000);
      expect(fetcher).toHaveBeenCalledTimes(2); // 不是 4
    });

    it("拉取期间门控翻假，完成后不复活定时器", async () => {
      const on = ref(true);
      let resolveFetch;
      const fetcher = vi.fn(
        () => new Promise((resolve) => { resolveFetch = resolve; })
      );
      mountPolling(fetcher, { intervalMs: 1000, enabled: () => on.value });

      await vi.advanceTimersByTimeAsync(1000); // 第 1 次拉取，挂在在途
      expect(fetcher).toHaveBeenCalledTimes(1);

      on.value = false; // 在途期间翻假 → watch 停表
      await nextTick();

      resolveFetch(); // 在途请求此刻才完成
      await flush();

      await vi.advanceTimersByTimeAsync(10000);
      expect(fetcher).toHaveBeenCalledTimes(1); // 未续排
    });
  });

  describe("在途守卫（至多一个请求）", () => {
    it("慢接口不堆叠：一次在途期间定时器推进多轮也只发一个请求", async () => {
      let resolveFetch;
      const fetcher = vi.fn(
        () => new Promise((resolve) => { resolveFetch = resolve; })
      );
      mountPolling(fetcher, { intervalMs: 1000 });

      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(1);

      // 请求耗时 5 个周期：旧 setInterval 写法这里会叠 5 个请求
      await vi.advanceTimersByTimeAsync(5000);
      expect(fetcher).toHaveBeenCalledTimes(1);

      resolveFetch();
      await flush();

      // 完成后才排下一轮 —— 速率降为「实际耗时」
      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(2);
    });

    it("手动 refresh 与定时 tick 不会并发", async () => {
      let resolveFetch;
      const fetcher = vi.fn(
        () => new Promise((resolve) => { resolveFetch = resolve; })
      );
      const { api } = mountPolling(fetcher, { intervalMs: 1000 });

      await vi.advanceTimersByTimeAsync(1000); // tick 发起第 1 个
      expect(fetcher).toHaveBeenCalledTimes(1);

      await api.refresh(); // 在途，refresh 直接返回不重复发
      expect(fetcher).toHaveBeenCalledTimes(1);

      resolveFetch();
      await flush();
    });
  });

  describe("refresh", () => {
    it("立即拉一次，但不重排既有节拍", async () => {
      const fetcher = vi.fn().mockResolvedValue(undefined);
      const { api } = mountPolling(fetcher, { intervalMs: 1000 });

      await vi.advanceTimersByTimeAsync(400); // 节拍已走 400ms
      await api.refresh();
      expect(fetcher).toHaveBeenCalledTimes(1);

      // refresh 不重置节拍：再走 600ms 就应到原定的第一次 tick
      await vi.advanceTimersByTimeAsync(600);
      expect(fetcher).toHaveBeenCalledTimes(2);
    });

    it("门控为假时 refresh 不启动轮询", async () => {
      const fetcher = vi.fn().mockResolvedValue(undefined);
      const { api } = mountPolling(fetcher, {
        intervalMs: 1000,
        enabled: () => false,
      });

      await api.refresh();
      expect(fetcher).toHaveBeenCalledTimes(1); // 显式调用仍然拉

      await vi.advanceTimersByTimeAsync(5000);
      expect(fetcher).toHaveBeenCalledTimes(1); // 但不会因此起表
    });
  });

  describe("错误处理", () => {
    it("单次失败不中断轮询，默认走 console.warn", async () => {
      const warn = vi.spyOn(console, "warn").mockImplementation(() => {});
      const fetcher = vi
        .fn()
        .mockRejectedValueOnce(new Error("网络抖动"))
        .mockResolvedValue(undefined);
      mountPolling(fetcher, { intervalMs: 1000 });

      await vi.advanceTimersByTimeAsync(1000);
      expect(warn).toHaveBeenCalled();

      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(2); // 下一轮照常

      warn.mockRestore();
    });

    it("持续失败不退化为快速重试（票 05 验收：失败时不加速）", async () => {
      // 手写 setInterval 的典型病灶：失败后仍然每 intervalMs 打一次，
      // 且多个视图各自决定「一直重试、不退避」。统一起表后，失败与成功的节拍一致：
      // 每次拉取完成后才排下一次，绝不因为失败而缩短间隔。
      const onError = vi.fn();
      const fetcher = vi.fn().mockRejectedValue(new Error("持续失败"));
      mountPolling(fetcher, { intervalMs: 2000, onError });

      // 2s：第 1 次（失败）
      await vi.advanceTimersByTimeAsync(2000);
      expect(fetcher).toHaveBeenCalledTimes(1);

      // 再过 2s：第 2 次 —— 节拍没变短
      await vi.advanceTimersByTimeAsync(2000);
      expect(fetcher).toHaveBeenCalledTimes(2);

      // 在「本该还没到点」的 1s 里不应有额外调用
      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(2);

      // 再满 2s：第 3 次
      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(3);
      expect(onError).toHaveBeenCalledTimes(3);
    });

    it("onError 可接管失败回调", async () => {
      const onError = vi.fn();
      const fetcher = vi.fn().mockRejectedValue(new Error("boom"));
      mountPolling(fetcher, { intervalMs: 1000, onError });

      await vi.advanceTimersByTimeAsync(1000);
      expect(onError).toHaveBeenCalledTimes(1);
      expect(onError.mock.calls[0][0].message).toBe("boom");
    });
  });

  describe("卸载清理", () => {
    it("卸载后不再排下一轮", async () => {
      const fetcher = vi.fn().mockResolvedValue(undefined);
      const { wrapper } = mountPolling(fetcher, { intervalMs: 1000 });

      await vi.advanceTimersByTimeAsync(1000);
      expect(fetcher).toHaveBeenCalledTimes(1);

      wrapper.unmount();
      await vi.advanceTimersByTimeAsync(10000);
      expect(fetcher).toHaveBeenCalledTimes(1);
    });

    it("卸载时在途请求不 abort，但完成后不续排", async () => {
      let resolveFetch;
      const fetcher = vi.fn(
        () => new Promise((resolve) => { resolveFetch = resolve; })
      );
      const { wrapper } = mountPolling(fetcher, { intervalMs: 1000 });

      await vi.advanceTimersByTimeAsync(1000);
      wrapper.unmount();

      resolveFetch();
      await flush();

      await vi.advanceTimersByTimeAsync(10000);
      expect(fetcher).toHaveBeenCalledTimes(1);
    });
  });

  describe("参数校验", () => {
    it("intervalMs 非正数时快速失败", () => {
      expect(() => mountPolling(vi.fn(), { intervalMs: 0 })).toThrow(
        /intervalMs/
      );
      expect(() => mountPolling(vi.fn(), {})).toThrow(/intervalMs/);
      expect(() => mountPolling(vi.fn(), { intervalMs: -1 })).toThrow(
        /intervalMs/
      );
    });
  });
  describe("换节拍（restart）", () => {
    it("restart 后按新间隔拉取，不再沿用构造时的间隔", async () => {
      const fetcher = vi.fn().mockResolvedValue(undefined);
      const h = mountPolling(fetcher, { intervalMs: 1000 });

      await vi.advanceTimersByTimeAsync(1000);
      const before = fetcher.mock.calls.length;

      h.api.restart(300);
      await vi.advanceTimersByTimeAsync(300);
      // 若仍按 1000ms 跑，这 300ms 内不会有新拉取
      expect(fetcher.mock.calls.length).toBeGreaterThan(before);
    });

    it("restart 不破坏「至多一个在途」", async () => {
      let release;
      const fetcher = vi.fn(
        () => new Promise((resolve) => { release = resolve; })
      );
      const h = mountPolling(fetcher, { intervalMs: 1000, immediate: true });

      await vi.advanceTimersByTimeAsync(0);
      h.api.restart(100);
      await vi.advanceTimersByTimeAsync(100);
      h.api.restart(100);
      await vi.advanceTimersByTimeAsync(100);

      // 首个请求仍未完成，后续 tick 必须被在途守卫挡掉
      expect(fetcher.mock.calls.length).toBeLessThanOrEqual(1);
      release();
      await flush();
    });

    it("卸载后 restart 不再起表", async () => {
      const fetcher = vi.fn().mockResolvedValue(undefined);
      const h = mountPolling(fetcher, { intervalMs: 1000 });
      h.wrapper.unmount();

      h.api.restart(10);
      await vi.advanceTimersByTimeAsync(100);
      expect(fetcher).not.toHaveBeenCalled();
    });
  });
});