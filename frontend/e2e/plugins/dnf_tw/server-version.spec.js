/**
 * 页面: dnf_tw 插件 / 版本管理
 * 用例: 服务端版本包上传预检、异步替换、文件回读、历史记录与容器恢复
 * 前置: WSL Docker 中有正在运行的 dnf-custom；平台已加载 plugin-dnf-tw；
 *       E2E_TEST_HOST_* 指向该 WSL 主机；平台可经 Docker socket 管理容器。
 * 通过标准:
 *  - manifest 暴露 /server-version，任务类型含 DNF_TW:serverVersionApply
 *  - 版本管理页可加载配置、选择 ZIP、预检并显示目标与 SHA-256
 *  - 应用后任务与历史均成功，dp2 标记文件按包内 SHA-256 落盘
 *  - 启动脚本含平台约定的完整 LD_PRELOAD，实例回到运行中
 *  - 清理阶段删除平台认领记录（保留 dnf-custom）并恢复所有测试改动
 */
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { inflateRawSync } from "node:zlib";
import { test, expect } from "@playwright/test";
import { e2eEnv } from "../../support/env.js";
import { skipWithoutTestHost } from "../../support/skip.js";
import {
  createApi,
  ensureHostByIp,
  login,
  removeHostsByName,
} from "../../support/api.js";
import { injectSession } from "../../support/session.js";

skipWithoutTestHost();

const E2E_DIR = resolve(dirname(fileURLToPath(import.meta.url)), "../..");
const FIXTURE_DIR = join(E2E_DIR, "fixtures", "dnf-tw");
const PREVIEW_ZIP = join(FIXTURE_DIR, "server-version-preview.zip");
const APPLY_ZIP = join(FIXTURE_DIR, "server-version-apply.zip");
const HOST_NAME = "e2e-dnf-tw-server-version-host";
const CONTAINER_NAME = process.env.E2E_DNF_CONTAINER_NAME ?? "dnf-custom";
const TEST_HOST_ADDRESS =
  process.env.E2E_DNF_TEST_HOST_ADDRESS ?? "172.17.0.1";
const MARKER_FILE = "e2e-server-version-marker.so";
const MARKER_PATH = `dp/${MARKER_FILE}`;
const SCRIPT_PATH = "run/start_game.sh";
const E2E_REMARK = "E2E server-version; container must be preserved";
const EXPECTED_PRELOAD =
  "/usr/lib/libjemalloc32.so.2:/usr/lib/libglibc_compat.so:/dp2/libdp2pre.so:/home/neople/game/frida.so";

test.describe.serial("dnf_tw 服务端版本替换", () => {
  test.setTimeout(10 * 60_000);

  let api = null;
  let hostId = null;
  let instanceId = null;
  let containerId = null;
  let createdHost = false;
  let owningHost = false;
  let createdInstance = false;
  let originalMarker = null;
  let originalScript = null;
  let applyFileSha = null;

  function responseText(response) {
    return `HTTP ${response?.status}, body=${JSON.stringify(response?.body).slice(0, 800)}`;
  }

  function expectSuccess(response, label) {
    expect(
      response.status,
      `[CHECK][FAIL] ${label}: HTTP status=${response.status}, body=${JSON.stringify(response.body).slice(0, 800)}`,
    ).toBe(200);
    expect(
      [0, 200, undefined],
      `[CHECK][FAIL] ${label}: HTTP status=${response.status}, result.code=${response.body?.code}, message=${response.body?.message}`,
    ).toContain(response.body?.code);
    return response.body?.data;
  }

  function wsl(args) {
    return execFileSync("wsl.exe", args, {
      encoding: "utf8",
      timeout: 60_000,
      stdio: ["ignore", "pipe", "pipe"],
    }).trim();
  }

  function docker(args) {
    return wsl(["-e", "docker", ...args]);
  }

  function containerRunning() {
    try {
      return docker([
        "inspect",
        "--format",
        "{{.State.Running}}",
        CONTAINER_NAME,
      ]) === "true";
    } catch {
      return false;
    }
  }

  function containerFileBytes(path) {
    return execFileSync(
      "wsl.exe",
      ["-e", "docker", "exec", CONTAINER_NAME, "cat", `/data/${path}`],
      {
        timeout: 60_000,
        stdio: ["ignore", "pipe", "pipe"],
      },
    );
  }

  function containerFileExists(path) {
    try {
      docker(["exec", CONTAINER_NAME, "test", "-f", `/data/${path}`]);
      return true;
    } catch {
      return false;
    }
  }

  function markerSha(bytes) {
    return createHash("sha256").update(Buffer.from(bytes)).digest("hex");
  }

  async function fileContent(path) {
    const res = await api.get(
      `/api/instances/${instanceId}/files/content?path=${encodeURIComponent(path)}`,
    );
    return expectSuccess(res, `读取实例文件 ${path}`);
  }

  async function fileSha(path) {
    const res = await api.getBuffer(
      `/api/instances/${instanceId}/files/download?path=${encodeURIComponent(path)}`,
    );
    expect(res.status, `[CHECK][FAIL] 下载实例文件 ${path}: ${responseText(res)}`).toBe(200);
    return markerSha(res.raw);
  }

  async function waitForTask(taskId) {
    let last = "PENDING";
    await expect
      .poll(
        async () => {
          const res = await api.get(`/api/tasks/${taskId}`);
          const task = expectSuccess(res, `任务 ${taskId}`);
          last = task?.status ?? "UNKNOWN";
          return last;
        },
        { timeout: 4 * 60_000, intervals: [2_000, 3_000, 5_000] },
      )
      .toMatch(/^(COMPLETED|SUCCEEDED|FAILED|CANCELLED)$/);
    if (!/^(COMPLETED|SUCCEEDED)$/.test(last)) {
      const logs = await api.get(`/api/tasks/${taskId}/logs`);
      const task = expectSuccess(
        await api.get(`/api/tasks/${taskId}`),
        `任务详情 ${taskId}`,
      );
      const entries = logs.body?.data ?? [];
      throw new Error(
        `[CHECK][FAIL] 版本任务 ${taskId} 终态 ${last}: `
          + `errorMessage=${task?.errorMessage ?? "<empty>"}; `
          + `stackTrace=${(task?.stackTrace ?? "<empty>").slice(0, 1600)}; `
          + `logs=${JSON.stringify(entries).slice(0, 1600)}`,
      );
    }
    return last;
  }

  async function waitForHistory(taskId) {
    let found = null;
    await expect
      .poll(
        async () => {
          const res = await api.get(
            `/api/plugin/dnf_tw/instances/${instanceId}/server-version/history`,
          );
          const list = expectSuccess(res, "版本替换历史");
          found = list.find((item) => item.taskId === taskId) ?? null;
          return found?.status ?? "MISSING";
        },
        { timeout: 60_000, intervals: [1_000, 2_000] },
      )
      .toBe("SUCCEEDED");
    return found;
  }

  function readDeclaredMarkerSha(zipPath) {
    const zip = readFileSync(zipPath);
    let offset = 0;
    while (offset + 30 <= zip.length) {
      if (zip.readUInt32LE(offset) !== 0x04034b50) break;
      const flags = zip.readUInt16LE(offset + 6);
      const method = zip.readUInt16LE(offset + 8);
      const compressedSize = zip.readUInt32LE(offset + 18);
      const nameLength = zip.readUInt16LE(offset + 26);
      const extraLength = zip.readUInt16LE(offset + 28);
      const nameStart = offset + 30;
      const name = zip.toString("utf8", nameStart, nameStart + nameLength);
      const dataStart = nameStart + nameLength + extraLength;
      const compressed = zip.subarray(dataStart, dataStart + compressedSize);
      if (name === "manifest.json") {
        if ((flags & 0x0800) === 0) {
          throw new Error("fixture manifest.json 缺少 UTF-8 标记");
        }
        const content = method === 8 ? inflateRawSync(compressed) : compressed;
        const manifest = JSON.parse(content.toString("utf8"));
        const marker = manifest.files.find((file) => file.path.endsWith(MARKER_FILE));
        if (!marker?.sha256) throw new Error("fixture manifest 缺少 marker SHA-256");
        return marker.sha256;
      }
      offset = dataStart + compressedSize;
    }
    throw new Error(`无法从 fixture 读取 manifest: ${zipPath}`);
  }

  async function getMarkerBytes() {
    const res = await api.getBuffer(
      `/api/instances/${instanceId}/files/download?path=${encodeURIComponent(MARKER_PATH)}`,
    );
    if (res.status !== 200) return null;
    return res.raw;
  }

  async function deleteAdoptedInstance() {
    if (!api || !instanceId) return;
    await api.delete(`/api/instances/${instanceId}?deleteContainer=false`);
  }

  async function removeStaleAdoptedInstances() {
    const res = await api.get(
      `/api/instances?hostId=${hostId}&gameCode=dnf_tw&size=100`,
    );
    const data = expectSuccess(res, "清理遗留 E2E 实例");
    const records = data?.records ?? data?.list ?? [];
    for (const record of records) {
      if (isE2eInstance(record)) {
        await api.delete(`/api/instances/${record.id}?deleteContainer=false`);
      }
    }
  }

  function isE2eInstance(record) {
    return record.remark === E2E_REMARK
      || record.instanceName === CONTAINER_NAME
      || record.runtimeMetadata?.containerName === CONTAINER_NAME;
  }

  test.beforeAll(async () => {
    execFileSync(
      process.execPath,
      [join(FIXTURE_DIR, "build-server-version-fixture.mjs")],
      { cwd: E2E_DIR, stdio: "inherit", timeout: 30_000 },
    );
    for (const path of [PREVIEW_ZIP, APPLY_ZIP]) {
      expect(existsSync(path), `[CHECK][FAIL] 缺少 fixture: ${path}`).toBe(true);
    }
    applyFileSha = readDeclaredMarkerSha(APPLY_ZIP);

    expect(containerRunning(), "[CHECK][FAIL] dnf-custom 未运行").toBe(true);
    containerId = docker([
      "inspect",
      "--format",
      "{{.Id}}",
      CONTAINER_NAME,
    ]);
    expect(containerId).toBeTruthy();
    originalMarker = containerFileExists(MARKER_PATH)
      ? containerFileBytes(MARKER_PATH)
      : null;
    originalScript = containerFileBytes(SCRIPT_PATH);

    const token = await login(
      e2eEnv.backendUrl,
      e2eEnv.adminUser,
      e2eEnv.adminPass,
    );
    api = createApi(e2eEnv.backendUrl, token);
    const manifest = expectSuccess(
      await api.get("/api/pf4j/plugin/dnf_tw/manifest"),
      "dnf_tw manifest",
    );
    const menu = (manifest?.frontend?.menus ?? []).find(
      (item) => item.path === "/server-version",
    );
    expect(menu, "[CHECK][FAIL] manifest 缺少版本管理菜单").toBeTruthy();

    const types = expectSuccess(await api.get("/api/tasks/types"), "任务类型清单");
    expect(
      (types ?? []).some(
        (item) =>
          item.source === "DNF_TW" &&
          item.taskType === "serverVersionApply",
      ),
      "[CHECK][FAIL] 未注册 DNF_TW:serverVersionApply",
    ).toBe(true);

    await removeHostsByName(api, HOST_NAME);
    const ensured = await ensureHostByIp(api, {
      name: HOST_NAME,
      ip: TEST_HOST_ADDRESS,
      sshPort: Number(e2eEnv.testHost.port),
      sshUsername: e2eEnv.testHost.username,
      sshPassword: e2eEnv.testHost.auth,
    });
    hostId = ensured.hostId;
    createdHost = ensured.created;
    owningHost = true;

    await removeStaleAdoptedInstances();
    const instances = expectSuccess(
      await api.get(
        `/api/instances?hostId=${hostId}&gameCode=dnf_tw&size=100`,
      ),
      "dnf_tw 实例清单",
    );
    const records = instances?.records ?? instances?.list ?? [];
    const existing = records.find(isE2eInstance);
    if (existing) {
      instanceId = existing.id;
    } else {
      const games = expectSuccess(await api.get("/api/games/list"), "游戏清单");
      const game = games.find((item) => item.gameCode === "dnf_tw");
      expect(game, "[CHECK][FAIL] 游戏元数据缺少 dnf_tw").toBeTruthy();
      instanceId = expectSuccess(
        await api.post(
          `/api/docker/hosts/${hostId}/containers/${containerId}/adopt`,
          {
            instanceName: CONTAINER_NAME,
            gameId: game.id,
            deployType: "docker-compose",
            workDir: "/home/haki/games/dnf_custom",
            projectName: "dnf-custom",
            containerWorkDir: "/data",
            remark: E2E_REMARK,
          },
        ),
        "认领 dnf-custom",
      );
      createdInstance = true;
    }
    console.log(
      `[CHECK][PASS] 已附着 dnf-custom: instanceId=${instanceId}, adopted=${createdInstance}`,
    );
  });

  test.afterAll(async () => {
    if (!api) return;
    test.setTimeout(3 * 60_000);
    try {
      if (!containerRunning()) {
        docker(["start", CONTAINER_NAME]);
      }
    } catch (error) {
      console.log(`[CHECK][WARN] 恢复 dnf-custom 运行失败: ${error.message}`);
    }
    try {
      if (instanceId && originalMarker === null) {
        docker(["exec", CONTAINER_NAME, "rm", "-f", `/data/${MARKER_PATH}`]);
      } else if (instanceId && originalMarker !== null) {
        execFileSync(
          "wsl.exe",
          [
            "-e",
            "docker",
            "exec",
            "-i",
            CONTAINER_NAME,
            "sh",
            "-c",
            `cat > /data/${MARKER_PATH}`,
          ],
          {
            input: originalMarker,
            timeout: 60_000,
            stdio: ["pipe", "pipe", "pipe"],
          },
        );
      }
    } catch (error) {
      console.log(`[CHECK][WARN] 原标记文件恢复失败: ${error.message}`);
    }
    try {
      if (instanceId && originalScript !== null) {
        execFileSync(
          "wsl.exe",
          [
            "-e",
            "docker",
            "exec",
            "-i",
            CONTAINER_NAME,
            "sh",
            "-c",
            `cat > /data/${SCRIPT_PATH}`,
          ],
          {
            input: originalScript,
            timeout: 60_000,
            stdio: ["pipe", "pipe", "pipe"],
          },
        );
      }
    } catch (error) {
      console.log(`[CHECK][WARN] 原启动脚本恢复失败: ${error.message}`);
    }
    if (createdInstance) {
      await deleteAdoptedInstance().catch(() => {});
    }
    if (owningHost || createdHost) {
      await removeHostsByName(api, HOST_NAME).catch(() => {});
    }
    await expect
      .poll(containerRunning, { timeout: 2 * 60_000, intervals: [2_000, 5_000] })
      .toBe(true);
  });

  test("版本管理页面可预检真实版本包", async ({ page }) => {
    await injectSession(page);
    await page.goto(
      `/extensions/app/dnf_tw/server-version?instanceId=${instanceId}`,
    );
    const root = page.locator(".page").first();
    await expect(root).toBeVisible({ timeout: 30_000 });
    await expect(root.getByText("版本包上传与预检", { exact: true })).toBeVisible();
    await expect(root.getByText("版本替换历史", { exact: true })).toBeVisible();

    const configResponse = page.waitForResponse(
      (res) =>
        res.request().method() === "GET" &&
        res.url().includes(`/instances/${instanceId}/server-version/config`),
      { timeout: 30_000 },
    );
    await root.getByRole("button", { name: "路径配置" }).click();
    const config = await configResponse;
    expect(config.ok(), `[CHECK][FAIL] 路径配置 API: HTTP ${config.status()}`).toBe(true);
    const dialog = page.getByRole("dialog").filter({ hasText: "实例路径与限制" });
    await expect(dialog).toBeVisible();
    await expect(
      dialog
        .locator(".el-form-item")
        .filter({ hasText: "DP2 目录" })
        .locator("input"),
    ).toHaveValue("dp/");
    await expect(
      dialog
        .locator(".el-form-item")
        .filter({ hasText: "启动脚本" })
        .locator("input"),
    ).toHaveValue(SCRIPT_PATH);
    await dialog.getByRole("button", { name: "取消" }).click();

    const inspectResponse = page.waitForResponse(
      (res) =>
        res.request().method() === "POST" &&
        res.url().includes(`/instances/${instanceId}/server-version/inspect`),
      { timeout: 60_000 },
    );
    await root.locator('input[type="file"]').setInputFiles(PREVIEW_ZIP);
    const inspected = await inspectResponse;
    const inspectedBody = await inspected.json();
    expect(
      inspected.ok(),
      `[CHECK][FAIL] 预检 API: HTTP ${inspected.status()} ${JSON.stringify(inspectedBody).slice(0, 500)}`,
    ).toBe(true);
    expect(inspectedBody?.data?.checksStartupScript).toBe(true);
    const dpFile = (inspectedBody?.data?.files ?? []).find(
      (file) => file.category === "DP2",
    );
    expect(dpFile?.targetPath).toBe(MARKER_PATH);
    expect(dpFile?.sha256).toMatch(/^[a-f0-9]{64}$/);

    await expect(root.getByText("DNF E2E 预检包", { exact: true })).toBeVisible();
    await expect(root.getByText("将检查启动脚本", { exact: true })).toBeVisible();
    await expect(root.getByText(MARKER_PATH, { exact: true })).toBeVisible();
    await expect(
      root.getByRole("button", { name: "停止实例并应用版本" }),
    ).toBeEnabled();
    console.log("[CHECK][PASS] UI 预检显示 DP2 映射、SHA-256 与启动脚本检查");
  });

  test("应用版本后任务、历史、文件与容器状态一致", async ({ page }) => {
    await injectSession(page);
    await page.goto(
      `/extensions/app/dnf_tw/server-version?instanceId=${instanceId}`,
    );
    const root = page.locator(".page").first();
    await expect(root).toBeVisible({ timeout: 30_000 });

    const inspectResponse = page.waitForResponse(
      (res) =>
        res.request().method() === "POST" &&
        res.url().includes(`/instances/${instanceId}/server-version/inspect`),
      { timeout: 60_000 },
    );
    await root.locator('input[type="file"]').setInputFiles(APPLY_ZIP);
    await inspectResponse;
    await expect(root.getByText("DNF E2E 版本替换", { exact: true })).toBeVisible();

    const applyResponse = page.waitForResponse(
      (res) =>
        res.request().method() === "POST" &&
        res.url().includes(`/instances/${instanceId}/server-version/apply`),
      { timeout: 60_000 },
    );
    await root.getByRole("button", { name: "停止实例并应用版本" }).click();
    const confirm = page.locator(".el-message-box");
    await expect(confirm).toBeVisible();
    await confirm.getByRole("button", { name: "确认执行" }).click();
    const applied = await applyResponse;
    const appliedBody = await applied.json();
    expect(
      applied.ok(),
      `[CHECK][FAIL] 提交版本任务: HTTP ${applied.status()} ${JSON.stringify(appliedBody).slice(0, 500)}`,
    ).toBe(true);
    const taskId = appliedBody?.data?.taskId;
    expect(taskId).toBeTruthy();

    const terminal = await waitForTask(taskId);
    const history = await waitForHistory(taskId);
    expect(["COMPLETED", "SUCCEEDED"]).toContain(terminal);
    expect(history.files?.length, "历史应包含至少一个文件结果").toBeGreaterThan(0);
    expect(history.files.every((file) => file.status === "WRITTEN")).toBe(true);

    const landedSha = await fileSha(MARKER_PATH);
    expect(landedSha).toMatch(/^[a-f0-9]{64}$/);
    expect(landedSha, "落盘 SHA-256 应等于 manifest 声明值").toBe(applyFileSha);
    expect(history.files.find((file) => file.targetPath === MARKER_PATH)?.sha256)
      .toBe(applyFileSha);
    expect(markerSha(await getMarkerBytes()), "实例文件下载内容应与历史 SHA 一致")
      .toBe(landedSha);

    const script = await fileContent(SCRIPT_PATH);
    expect(script.content).toContain(
      `LD_PRELOAD="${EXPECTED_PRELOAD}"`,
    );
    expect(history.startedAt).toBeTruthy();
    expect(history.finishedAt).toBeTruthy();
    expect(history.stopped).toBe(true);
    expect(history.restarted).toBe(true);

    await expect
      .poll(
        async () => {
          const res = await api.get(`/api/instances/${instanceId}/status`);
          return expectSuccess(res, "实例状态").runStatus;
        },
        { timeout: 3 * 60_000, intervals: [3_000, 5_000, 10_000] },
      )
      .toBe(1);
    expect(containerRunning(), "dnf-custom 应恢复运行").toBe(true);
    console.log(
      `[CHECK][PASS] task=${taskId}, markerSha=${landedSha}, 容器与实例均已恢复运行`,
    );
  });
});
