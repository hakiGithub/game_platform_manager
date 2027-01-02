/**
 * 页面: 公开独立服务器大厅（/server-lobby）
 * 用例: 匿名无登录访问、独立外壳（无后台侧边栏/顶栏）、公开只读白名单接口、Steam 连接与筛选、后台入口移除
 * 前置: 受管隔离后端与临时 SQLite（runner 提供 E2E_DB_PATH）；Python 标准库 sqlite3。
 *       主机通过平台 API 创建但不发起 SSH，实例行只写入隔离临时库，结束后物理清理。零 SKIP。
 */
import { test, expect } from "@playwright/test";
import { execFileSync } from "node:child_process";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { injectSession } from "../support/session.js";
import { createApi, login } from "../support/api.js";
import { e2eEnv } from "../support/env.js";

const PREFIX = "SL-E2E-";
const SSH_HOST_IP = "198.51.100.77";
const DOMAIN = "lobby-sl.example.test";
const LOBBY_ENDPOINT = `${DOMAIN}:27055`;
const PYTHON =
  process.env.PYTHON_BIN ||
  (process.platform === "win32" ? "python" : "python3");

const SQLITE_SCRIPT = `
import json, sqlite3, sys
db_path, host_id, payload, prefix_like = sys.argv[1], int(sys.argv[2]), json.loads(sys.argv[3]), sys.argv[4]
conn = sqlite3.connect(db_path, timeout=20)
try:
    cur = conn.cursor()
    if payload["action"] == "seed":
        for row in payload["rows"]:
            cur.execute(
                """INSERT INTO game_instance
                   (instance_name, host_id, game_id, game_code, deploy_type, port_config,
                    run_status, online_players, config_info, install_path, is_deleted, remark, create_time, update_time)
                   VALUES (?, ?, ?, ?, 'docker', ?, ?, ?, ?, '/tmp/sl-e2e', 0, ?, datetime('now'), datetime('now'))""",
                (row["name"], host_id, row["gameId"], row["gameCode"], json.dumps(row["portConfig"]),
                 row["status"], row["players"], json.dumps(row["configInfo"]), row.get("remark", "")),
            )
    elif payload["action"] == "cleanup":
        cur.execute("DELETE FROM game_instance WHERE host_id = ? AND instance_name LIKE ?", (host_id, prefix_like))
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
  return page.locator('[data-testid="lobby-card"]', { hasText: text });
}

test.describe.serial("公开独立服务器大厅", () => {
  let api = null;
  let dbPath = "";
  let hostId = null;
  const gameIds = {};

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
      name: `${PREFIX}节点`,
      ip: SSH_HOST_IP,
      sshPort: 22,
      sshUsername: "sl-e2e",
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
          name: `${PREFIX}L4D2-曙光战役`,
          gameCode: "l4d2",
          gameId: gameIds.l4d2,
          status: 1,
          players: 7,
          portConfig: { game: 27055 },
          configInfo: {
            maxPlayers: 16,
            connectAddress: DOMAIN,
            connectPort: 27055,
            rconPassword: "lobby-e2e-rcon-secret",
          },
          remark: "内部运维备注-secret-remark",
        },
        {
          name: `${PREFIX}MC-方块世界`,
          gameCode: "minecraft",
          gameId: gameIds.minecraft,
          status: 1,
          players: 12,
          portConfig: { game: 25595 },
          configInfo: { MAX_PLAYERS: 30, serverPassword: "lobby-mc-secret" },
        },
        {
          name: `${PREFIX}Rust-已停止`,
          gameCode: "rust",
          gameId: gameIds.rust,
          status: 0,
          players: 0,
          portConfig: { game: 28025 },
          configInfo: {},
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
      runSqlite(dbPath, hostId, { action: "cleanup", rows: [] });
    }
  });

  test("匿名公开接口只返回在线白名单，管理接口对匿名请求返回 401", async () => {
    const publicRes = await fetch(`${e2eEnv.backendUrl}/api/server-lobby`);
    expect(publicRes.status).toBe(200);
    const body = await publicRes.json();
    const items = body.data;
    expect(items).toHaveLength(2);
    expect(items.every((item) => item.status === "running")).toBe(true);

    const steam = items.find((item) =>
      item.instanceName.endsWith("L4D2-曙光战役"),
    );
    expect(steam).toBeTruthy();
    expect(steam.endpoint).toBe(LOBBY_ENDPOINT);
    expect(steam.launchUrl).toBe(`steam://connect/${LOBBY_ENDPOINT}`);
    expect(steam.connectCommand).toBe(`connect ${LOBBY_ENDPOINT}`);
    expect(steam.statusText).toBe("在线");

    for (const item of items) {
      expect(item).not.toHaveProperty("hostIp");
      expect(item).not.toHaveProperty("hostId");
      expect(item).not.toHaveProperty("remark");
      expect(item).not.toHaveProperty("configInfo");
      expect(item).not.toHaveProperty("configuredConnectAddress");
    }
    const serialized = JSON.stringify(items);
    const steamSerialized = JSON.stringify(steam);
    expect(steamSerialized).not.toContain(SSH_HOST_IP);
    expect(serialized).not.toContain("lobby-e2e-rcon-secret");
    expect(serialized).not.toContain("secret-remark");
    expect(serialized).not.toContain("已停止");

    const protectedList = await fetch(
      `${e2eEnv.backendUrl}/api/server-browser`,
    );
    expect(protectedList.status).toBe(401);
    const steamId = steam.instanceId;
    const protectedWrite = await fetch(
      `${e2eEnv.backendUrl}/api/server-browser/${steamId}/connection`,
      {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ address: "evil.example.test" }),
      },
    );
    expect(protectedWrite.status).toBe(401);
  });

  test("无 localStorage token 直接打开 /server-lobby，展示独立站点与卡片而不出现后台外壳", async ({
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
            window.__lobbySteamHref = link.getAttribute("href");
          }
        },
        true,
      );
    });
    await page.goto("/server-lobby");
    await expect(page).toHaveURL(/\/server-lobby$/);
    await expect(
      page.getByRole("heading", { name: "游戏服务器大厅", exact: true }),
    ).toBeVisible();
    await expect(page.locator(".sidebar")).toHaveCount(0);
    await expect(page.locator(".main-layout")).toHaveCount(0);
    expect(await page.evaluate(() => localStorage.getItem("token"))).toBeNull();

    await page.getByRole("searchbox", { name: "搜索服务器" }).fill(PREFIX);
    await expect(page.locator('[data-testid="lobby-card"]')).toHaveCount(2);
    const steamCard = card(page, `${PREFIX}L4D2-曙光战役`);
    await expect(steamCard).toContainText("四人合作生存射击");
    await expect(steamCard).toContainText("7 / 16");
    await expect(steamCard.getByTestId("lobby-endpoint")).toHaveText(
      LOBBY_ENDPOINT,
    );
    await expect(steamCard.getByTestId("lobby-launch")).toHaveAttribute(
      "href",
      `steam://connect/${LOBBY_ENDPOINT}`,
    );
    await expect(page.getByText(`${PREFIX}Rust-已停止`)).toHaveCount(0);
    await expect(page.getByRole("button", { name: "连接设置" })).toHaveCount(0);
    await expect(page.getByRole("button", { name: "管理实例" })).toHaveCount(0);

    await expect
      .poll(() =>
        steamCard
          .locator("img")
          .evaluate((img) => img.complete && img.naturalWidth > 0),
      )
      .toBe(true);
    await steamCard.getByTestId("lobby-launch").click();
    expect(await page.evaluate(() => window.__lobbySteamHref)).toBe(
      `steam://connect/${LOBBY_ENDPOINT}`,
    );

    await steamCard
      .getByRole("button", {
        name: `复制地址 ${PREFIX}L4D2-曙光战役`,
        exact: true,
      })
      .click();
    await expect
      .poll(() => page.evaluate(() => navigator.clipboard.readText()))
      .toBe(LOBBY_ENDPOINT);

    await expect(page.locator(".el-message")).toHaveCount(0, { timeout: 6000 });
    await page.screenshot({
      path: join(tmpdir(), "server-lobby-public.png"),
      fullPage: true,
    });
    await page.setViewportSize({ width: 390, height: 844 });
    await page.screenshot({
      path: join(tmpdir(), "server-lobby-public-mobile.png"),
      fullPage: true,
    });
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - window.innerWidth,
    );
    expect(overflow).toBeLessThanOrEqual(1);
  });

  test("公开页只显示在线实例，关键词与游戏标签筛选及人数排序生效", async ({
    page,
  }) => {
    await page.goto("/server-lobby");
    await page.getByRole("searchbox", { name: "搜索服务器" }).fill(PREFIX);
    const cards = page.locator('[data-testid="lobby-card"]');
    await expect(cards).toHaveCount(2);
    await expect(cards.first()).toContainText("MC-方块世界");

    await page.getByRole("button", { name: /^Minecraft Server/ }).click();
    await expect(cards).toHaveCount(1);
    await expect(cards.first()).toContainText("MC-方块世界");

    await page.getByRole("button", { name: /^全部游戏/ }).click();
    await page.getByRole("searchbox", { name: "搜索服务器" }).fill("曙光战役");
    await expect(cards).toHaveCount(1);
    await expect(cards.first()).toContainText("曙光战役");
  });

  test("后台侧边栏无大厅入口，旧管理地址重定向到独立 URL", async ({ page }) => {
    await injectSession(page);
    await page.goto("/workspace/overview");
    await expect(
      page.locator(".sidebar .el-menu-item", { hasText: "服务器大厅" }),
    ).toHaveCount(0);

    await page.goto("/services/server-browser");
    await expect(page).toHaveURL(/\/server-lobby$/);
    await expect(
      page.getByRole("heading", { name: "游戏服务器大厅", exact: true }),
    ).toBeVisible();
    await expect(page.locator(".sidebar")).toHaveCount(0);
  });
});
