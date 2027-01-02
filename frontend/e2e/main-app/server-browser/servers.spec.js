/**
 * 页面: 服务器大厅（/services/server-browser）
 * 用例: 真实只读聚合接口 / Steam 卡片链接与命令 / 可连接筛选 / 公网入口覆盖
 * 前置: 受管隔离后端与临时 SQLite（runner 提供 E2E_DB_PATH）；Python 标准库 sqlite3；
 *       主机记录通过平台 API 创建但不发起 SSH，实例行只写入隔离临时库，不部署远端资源。
 * 通过标准:
 *  - 接口返回白名单字段且 Steam launchUrl 为 steam://connect/address:port，绝不泄露密码/configInfo；
 *  - 默认只展示运行中可连接实例，切换「仅看可连接」后展示停止实例但禁用连接；
 *  - 卡片展示简介、图标、人数与地址，复制地址写入真实剪贴板，Steam href 正确；
 *  - 连接设置弹窗修改/恢复玩家入口地址并持久化到后端，主机 SSH 地址不变；
 *  - 游戏筛选与关键词筛选生效，测试数据在用例结束时清理。零 SKIP。
 */
import { test, expect } from "@playwright/test";
import { execFileSync } from "node:child_process";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { injectSession } from "../../support/session.js";
import { createApi, login } from "../../support/api.js";
import { e2eEnv } from "../../support/env.js";

const PREFIX = "SB-E2E-";
const HOST_IP = "198.51.100.77";
const STEAM_ENDPOINT = `${HOST_IP}:27035`;
const PYTHON =
  process.env.PYTHON_BIN ||
  (process.platform === "win32" ? "python" : "python3");

const SQLITE_SCRIPT = `
import json, sqlite3, sys
db_path, host_id, payload = sys.argv[1], int(sys.argv[2]), json.loads(sys.argv[3])
conn = sqlite3.connect(db_path, timeout=20)
try:
    cur = conn.cursor()
    if payload["action"] == "seed":
        for row in payload["rows"]:
            cur.execute(
                """INSERT INTO game_instance
                   (instance_name, host_id, game_id, game_code, deploy_type, port_config,
                    run_status, online_players, config_info, install_path, is_deleted, create_time, update_time)
                   VALUES (?, ?, ?, ?, 'docker', ?, ?, ?, ?, '/tmp/sb-e2e', 0, datetime('now'), datetime('now'))""",
                (row["name"], host_id, row["gameId"], row["gameCode"], json.dumps(row["portConfig"]),
                 row["status"], row["players"], json.dumps(row["configInfo"])),
            )
    elif payload["action"] == "cleanup":
        cur.execute("DELETE FROM game_instance WHERE host_id = ? AND instance_name LIKE ?", (host_id, sys.argv[4]))
        cur.execute("DELETE FROM host_info WHERE id = ?", (host_id,))
    conn.commit()
finally:
    conn.close()
`;

function runSqlite(dbPath, hostId, payload) {
  execFileSync(
    PYTHON,
    [
      "-c",
      SQLITE_SCRIPT,
      dbPath,
      String(hostId),
      JSON.stringify(payload),
      `${PREFIX}%`,
    ],
    {
      encoding: "utf8",
      timeout: 30_000,
    },
  );
}

function card(page, text) {
  return page.locator('[data-testid="server-card"]', { hasText: text });
}

test.describe.serial("服务器大厅", () => {
  let api = null;
  let dbPath = "";
  let hostId = null;
  let gameIds = {};

  test.beforeAll(async () => {
    dbPath = process.env.E2E_DB_PATH || "";
    if (!dbPath) {
      throw new Error(
        "E2E_DB_PATH 未由受管 runner 提供；服务器大厅用例拒绝 SKIP，请在受管模式执行",
      );
    }
    const token = await login(
      e2eEnv.backendUrl,
      e2eEnv.adminUser,
      e2eEnv.adminPass,
    );
    api = createApi(e2eEnv.backendUrl, token);

    const createdHost = await api.post("/api/hosts", {
      name: `${PREFIX}Host-${Date.now()}`,
      ip: HOST_IP,
      sshPort: 22,
      sshUsername: "sb-e2e",
      sshPassword: "isolated-fixture-not-a-real-host",
    });
    hostId = createdHost.body?.data?.id;
    expect(
      hostId,
      `隔离主机记录创建失败: ${JSON.stringify(createdHost.body)}`,
    ).toBeTruthy();

    for (const code of ["l4d2", "minecraft", "rust"]) {
      const game = await api.get(`/api/games/code/${code}`);
      const id = game.body?.data?.id;
      expect(id, `内置游戏元数据缺少 ${code}`).toBeTruthy();
      gameIds[code] = id;
    }

    runSqlite(dbPath, hostId, {
      action: "seed",
      rows: [
        {
          name: `${PREFIX}Steam-L4D2`,
          gameCode: "l4d2",
          gameId: gameIds.l4d2,
          status: 1,
          players: 7,
          portConfig: { game: 27035, query: 27035 },
          configInfo: {
            maxPlayers: 16,
            rconPassword: "e2e-rcon-secret-must-not-leak",
          },
        },
        {
          name: `${PREFIX}MC-生存世界`,
          gameCode: "minecraft",
          gameId: gameIds.minecraft,
          status: 1,
          players: 3,
          portConfig: { game: 25595 },
          configInfo: {
            GAME_PORT: 25595,
            MAX_PLAYERS: 20,
            serverPassword: "mc-secret-must-not-leak",
          },
        },
        {
          name: `${PREFIX}Rust-已停止`,
          gameCode: "rust",
          gameId: gameIds.rust,
          status: 0,
          players: 0,
          portConfig: { game: 28025 },
          configInfo: { rconPassword: "rust-secret-must-not-leak" },
        },
        {
          name: `${PREFIX}未安装记录`,
          gameCode: "l4d2",
          gameId: gameIds.l4d2,
          status: 7,
          players: 0,
          portConfig: { game: 27115 },
          configInfo: {},
        },
      ],
    });
  });

  test.afterAll(async () => {
    if (dbPath && hostId) {
      try {
        runSqlite(dbPath, hostId, { action: "cleanup", rows: [] });
      } finally {
        if (api) await api.delete(`/api/hosts/${hostId}`).catch(() => {});
      }
    }
  });

  test("只读接口返回准确连接参数且不泄露 configInfo 或密码", async () => {
    const res = await api.get(
      `/api/server-browser?keyword=${encodeURIComponent(PREFIX)}`,
    );
    expect(res.status).toBe(200);
    expect(res.body.code).toBe(200);
    const items = res.body.data;
    expect(items).toHaveLength(3);
    const steam = items.find((item) =>
      item.instanceName.endsWith("Steam-L4D2"),
    );
    expect(steam).toBeTruthy();
    expect(steam.connectable).toBe(true);
    expect(steam.endpoint).toBe(STEAM_ENDPOINT);
    expect(steam.launchUrl).toBe(`steam://connect/${STEAM_ENDPOINT}`);
    expect(steam.connectCommand).toBe(`connect ${STEAM_ENDPOINT}`);
    expect(steam.description.length).toBeGreaterThan(10);
    expect(steam.onlinePlayers).toBe(7);
    expect(steam.maxPlayers).toBe(16);
    const serialized = JSON.stringify(items);
    expect(serialized).not.toContain("configInfo");
    expect(serialized).not.toContain("must-not-leak");
    expect(serialized).not.toContain("rconPassword");

    const only = await api.get(
      `/api/server-browser?keyword=${encodeURIComponent(PREFIX)}&connectableOnly=true`,
    );
    expect(only.body.data).toHaveLength(2);
    expect(only.body.data.every((item) => item.connectable)).toBe(true);
  });

  test("侧边栏进入大厅，卡片展示简介并提供 Steam 链接、剪贴板与状态筛选", async ({
    page,
    context,
  }) => {
    await context.grantPermissions(["clipboard-read", "clipboard-write"]);
    await page.addInitScript(() => {
      document.addEventListener(
        "click",
        (event) => {
          const link = event.target.closest("a[href^='steam:']");
          if (link) {
            event.preventDefault();
            window.__capturedSteamUrl = link.getAttribute("href");
          }
        },
        true,
      );
    });
    await injectSession(page);
    await page.goto("/workspace/overview");
    await page
      .locator(".sidebar")
      .getByText("服务器大厅", { exact: true })
      .click();
    await expect(page).toHaveURL(/\/services\/server-browser$/);
    await expect(
      page.getByRole("heading", { name: "服务器大厅", exact: true }),
    ).toBeVisible();
    await expect(page.locator(".el-menu-item.is-active")).toContainText(
      "服务器大厅",
    );

    const search = page.getByRole("textbox", { name: "搜索服务器" });
    await search.fill(PREFIX);
    await expect(page.locator('[data-testid="server-card"]')).toHaveCount(2);
    const steamCard = card(page, `${PREFIX}Steam-L4D2`);
    await expect(steamCard).toContainText("求生之路2");
    await expect(steamCard).toContainText("丧尸");
    await expect(steamCard).toContainText("7 / 16");
    await expect(steamCard.getByTestId("server-endpoint")).toHaveText(
      STEAM_ENDPOINT,
    );
    await expect(steamCard.getByTestId("launch-server")).toHaveAttribute(
      "href",
      `steam://connect/${STEAM_ENDPOINT}`,
    );
    await expect(card(page, `${PREFIX}Rust-已停止`)).toHaveCount(0);
    await page.screenshot({
      path: join(tmpdir(), "server-browser-e2e.png"),
      fullPage: true,
    });

    await steamCard.getByTestId("launch-server").click();
    expect(await page.evaluate(() => window.__capturedSteamUrl)).toBe(
      `steam://connect/${STEAM_ENDPOINT}`,
    );

    await steamCard
      .getByRole("button", { name: `复制地址 ${PREFIX}Steam-L4D2` })
      .click();
    await expect
      .poll(() => page.evaluate(() => navigator.clipboard.readText()))
      .toBe(STEAM_ENDPOINT);

    await page.getByTestId("connectable-only").click();
    await expect(page.locator('[data-testid="server-card"]')).toHaveCount(3);
    const stoppedCard = card(page, `${PREFIX}Rust-已停止`);
    await expect(stoppedCard.getByTestId("connect-disabled")).toBeDisabled();
    await expect(stoppedCard).toContainText("实例当前已停止");
    await expect(page.locator(`text=${PREFIX}未安装记录`)).toHaveCount(0);
  });

  test("关键词与游戏筛选可用，未安装记录不会混入", async ({ page }) => {
    await injectSession(page);
    await page.goto("/services/server-browser");
    await page.getByRole("textbox", { name: "搜索服务器" }).fill("MC-生存世界");
    await expect(page.locator('[data-testid="server-card"]')).toHaveCount(1);
    await expect(card(page, "MC-生存世界")).toContainText("25595");
    await expect(card(page, "MC-生存世界")).not.toContainText("steam://");

    await page.getByRole("button", { name: "重置筛选" }).click();
    await expect(page.getByRole("textbox", { name: "搜索服务器" })).toHaveValue(
      "",
    );
    await page.getByTestId("connectable-only").click();
    await page.locator(".game-select").click();
    await page
      .locator(".el-select-dropdown__item:visible", { hasText: "Rust" })
      .first()
      .click();
    await expect(page.locator('[data-testid="server-card"]')).toHaveCount(1);
    await expect(page.locator('[data-testid="server-card"]')).toContainText(
      "Rust",
    );
  });

  test("连接设置弹窗覆盖与恢复公网玩家入口并持久化", async ({ page }) => {
    await injectSession(page);
    await page.goto("/services/server-browser");
    await page.getByRole("textbox", { name: "搜索服务器" }).fill("Steam-L4D2");
    const steamCard = card(page, `${PREFIX}Steam-L4D2`);
    await expect(steamCard).toHaveCount(1);

    await steamCard.getByRole("button", { name: "连接设置" }).click();
    const dialog = page.getByRole("dialog");
    await expect(dialog).toContainText("玩家连接设置");
    const addressInput = dialog.locator(
      'input[placeholder*="play.example.com"]',
    );
    await addressInput.fill("lobby-sb-e2e.example.test");
    await dialog
      .getByTestId("connection-port-input")
      .locator("input")
      .fill("27123");
    await dialog.getByRole("button", { name: "保存设置" }).click();
    await expect(dialog).toBeHidden();
    await expect(steamCard.getByTestId("server-endpoint")).toHaveText(
      "lobby-sb-e2e.example.test:27123",
    );
    await expect(steamCard.getByTestId("launch-server")).toHaveAttribute(
      "href",
      "steam://connect/lobby-sb-e2e.example.test:27123",
    );

    const persisted = await api.get("/api/server-browser?keyword=Steam-L4D2");
    const persistedSteam = persisted.body.data.find((item) =>
      item.instanceName.endsWith("Steam-L4D2"),
    );
    expect(persistedSteam.configuredConnectAddress).toBe(
      "lobby-sb-e2e.example.test",
    );
    expect(persistedSteam.port).toBe(27123);
    expect(persistedSteam.hostIp).toBe(HOST_IP);

    await steamCard.getByRole("button", { name: "连接设置" }).click();
    await page
      .getByRole("dialog")
      .getByRole("button", { name: "恢复默认" })
      .click();
    await expect(page.getByRole("dialog")).toBeHidden();
    await expect(steamCard.getByTestId("server-endpoint")).toHaveText(
      STEAM_ENDPOINT,
    );
  });
});
