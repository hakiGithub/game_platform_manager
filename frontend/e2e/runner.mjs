// E2E runner：一条命令完成「起栈 → 跑用例 → 报告 → 清理」（规格：.scratch/ui-e2e-automation/spec.md）
//
// 用法：
//   npm run e2e                     # 受管模式（默认）：临时 SQLite 起后端+前端 → playwright → 清理
//   E2E_FAST=1 npm run e2e          # 受管模式跳过 mvn 编译（要求之前编译过一次，存在 core/target/cp.txt）
//   npm run e2e -- --attach         # 附着模式：不对 E2E_BASE_URL（缺省 http://localhost:3000）起栈，只跑用例
//
// 重复执行安全：受管模式启动前清掉上次残留的临时库；端口脚本自动避开被占用的前端端口。
import { spawn, spawnSync } from "node:child_process";
import net from "node:net";
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { basename, dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { createApi, login } from "./support/api.js";
import { parseE2eArgs } from "./support/e2e-args.js";
import { e2eEnv } from "./support/env.js";
import { DEFAULT_JSON_REPORT, LAST_RUN_DIR, finalizeSummary } from "./support/run-summary.mjs";

const E2E_DIR = resolve(dirname(fileURLToPath(import.meta.url)));
const FRONTEND_DIR = resolve(E2E_DIR, "..");
const PROJECT_DIR = resolve(FRONTEND_DIR, "..");
const TMP_DIR = join(E2E_DIR, ".tmp");
const ROUND_BLOB_DIR = join(TMP_DIR, "round-blobs");
const ROUND_JSON_DIR = join(TMP_DIR, "round-json");
// 票 03：单轮模式与整轮分组都落盘同一个 summary，数据源是 Playwright JSON 报告
const SINGLE_JSON_REPORT = DEFAULT_JSON_REPORT;
const FRONTEND_PORT_FILE = join(PROJECT_DIR, "logs", "frontend.port");
const BACKEND_PID_FILE = join(PROJECT_DIR, "backend", "logs", "game-platform-manager.pid");
const BACKEND_ARG_FILE_POINTER = join(
  PROJECT_DIR,
  "backend",
  "logs",
  "game-platform-jvm-args.path",
);
const FRONTEND_PID_FILE = join(PROJECT_DIR, "frontend", "logs", "frontend.pid");
const VITE_CACHE_DIR = join(FRONTEND_DIR, "node_modules", ".vite");
/** WSL 无 JDK 时后端跑在 docker 容器里，清理要按容器名走 */
let MANAGED_BACKEND_CONTAINER = null;

const {
  attach: ATTACH,
  round: ROUND,
  group: GROUP,
  playwrightArgs: PLAYWRIGHT_ARGS,
} = parseE2eArgs(process.argv.slice(2));
let BASE_URL = e2eEnv.baseUrl;
let BACKEND_URL = e2eEnv.backendUrl;
let FRONTEND_PORT = new URL(BASE_URL).port || "80";
let BACKEND_PORT = new URL(BACKEND_URL).port || "80";

const log = (msg) => console.log(`[e2e-runner] ${msg}`);
const check = (name, ok, actual, remediation) => {
  console.log(`[CHECK][${ok ? "PASS" : "FAIL"}] ${name}: ${actual}`);
  if (!ok && remediation) {
    console.log(`  remediation: ${remediation}`);
  }
};

function run(cmd, args, opts = {}) {
  const r = spawnSync(cmd, args, {
    cwd: PROJECT_DIR,
    stdio: "inherit",
    shell: false,
    maxBuffer: 64 * 1024 * 1024,
    ...opts,
  });
  if (r.error) {
    log(`spawn ${cmd} 失败: ${r.error.message}`);
  }
  return r;
}

// 通用轮询：check() 返回 null = 就绪，返回字符串 = 未就绪原因，抛异常 = 瞬时失败继续等
async function pollUntil(check, label, timeoutMs = 240_000) {
  const deadline = Date.now() + timeoutMs;
  let lastErr = "never tried";
  while (Date.now() < deadline) {
    try {
      lastErr = await check();
      if (lastErr === null) {
        log(`${label} 已就绪`);
        return;
      }
    } catch (e) {
      lastErr = e.message;
    }
    await new Promise((r) => setTimeout(r, 2000));
  }
  throw new Error(
    `${label} 在 ${timeoutMs / 1000}s 内未就绪（最后状态: ${lastErr}）`,
  );
}

async function waitForHttp(url, label, timeoutMs = 240_000) {
  try {
    let lastStatus = "no response";
    await pollUntil(
      async () => {
        const res = await fetch(url, { signal: AbortSignal.timeout(3000) });
        lastStatus = `HTTP ${res.status}`;
        return res.status > 0 ? null : "no response";
      },
      label,
      timeoutMs,
    );
    check(`${label} HTTP 就绪`, true, `url=${url}, status=${lastStatus}`);
  } catch (error) {
    check(
      `${label} HTTP 就绪`,
      false,
      `${url} -> ${error.message}`,
      `确认端口 ${FRONTEND_PORT} 有进程监听，并查看 logs/frontend.log`,
    );
    throw error;
  }
}

// 后端就绪标准 = 种子管理员真实登录成功。DatabaseInitializer 是 CommandLineRunner，
// 在 Tomcat 可服务之后才建核心表（sys_user 等）——端口能通 ≠ 可以开测。
async function waitForBackendLogin(backendUrl, timeoutMs = 240_000) {
  let actual = "尚未尝试";
  try {
    await pollUntil(
      async () => {
        const token = await login(
          backendUrl,
          e2eEnv.adminUser,
          e2eEnv.adminPass,
        );
        if (!token) return "登录响应无 token";

        // 游戏元数据在端口绑定前完成扫描写库（见 GameMetadataInitListener）；
        // 种子脚本只有少量游戏，这里以「内置元数据已全量入库」（与 games.spec
        // 的 >=100 守护一致）作为业务就绪信号，避免启动期写库与登录事务交错。
        const api = createApi(backendUrl, token);
        const games = await api.get("/api/games/list");
        const list = games.body?.data;
        actual = `login=ok, gamesHttp=${games.status}, games=${Array.isArray(list) ? list.length : "n/a"}`;
        if (games.status !== 200 || !Array.isArray(list) || list.length < 100) {
          return `游戏元数据尚未就绪（HTTP ${games.status}, count=${Array.isArray(list) ? list.length : "n/a"}）`;
        }
        return null;
      },
      "后端（登录验证）",
      timeoutMs,
    );
    check("后端登录与游戏元数据就绪", true, actual);
  } catch (error) {
    check(
      "后端登录与游戏元数据就绪",
      false,
      `${backendUrl} -> ${error.message} (${actual})`,
      `确认端口 ${BACKEND_PORT} 有后端进程、种子管理员凭据有效，并查看 logs/backend.log`,
    );
    throw error;
  }
}

function readPidFile(file) {
  if (!existsSync(file)) return null;
  const value = readFileSync(file, "utf8").trim();
  return /^\d+$/.test(value) ? value : null;
}

function processCommandLine(pid) {
  if (process.platform === "win32") {
    return (
      spawnSync(
        "pwsh",
        [
          "-NoProfile",
          "-NonInteractive",
          "-Command",
          `(Get-CimInstance Win32_Process -Filter 'ProcessId = ${pid}').CommandLine`,
        ],
        { encoding: "utf8" },
      ).stdout ?? ""
    );
  }
  return spawnSync("ps", ["-p", pid, "-o", "command="], { encoding: "utf8" }).stdout ?? "";
}

function backendArgFile() {
  if (!existsSync(BACKEND_ARG_FILE_POINTER)) return null;
  const value = readFileSync(BACKEND_ARG_FILE_POINTER, "utf8").trim();
  return value || null;
}

function commandUsesArgFile(commandLine, argFile) {
  if (!argFile) return false;
  const normalized = commandLine.replaceAll("/", "\\").toLowerCase();
  return normalized.includes(argFile.replaceAll("/", "\\").toLowerCase());
}

function listenerPids(port) {
  if (process.platform === "win32") {
    const out =
      spawnSync("netstat", ["-ano"], { encoding: "utf8" }).stdout ?? "";
    return out
      .split("\n")
      .map((line) => line.trim().split(/\s+/))
      .filter(
        (cols) =>
          cols.length >= 5 &&
          cols[0] === "TCP" &&
          cols[1].endsWith(`:${port}`) &&
          cols[3] === "LISTENING",
      )
      .map((cols) => cols[4]);
  }
  return (spawnSync("lsof", ["-ti", `:${port}`], { encoding: "utf8" }).stdout ?? "")
    .split("\n")
    .filter(Boolean);
}

// lsof 看不到 docker --network host 的监听（端口在容器 netns 外的同一张表里，
// 但 lsof 只按进程 fd 归属）；就绪判定与选端口必须用真实 connect 探活。
async function isPortOpen(port, host = "127.0.0.1") {
  return new Promise((resolvePort) => {
    const socket = net.connect({ port: Number(port), host });
    const done = (open) => {
      socket.removeAllListeners();
      socket.destroy();
      resolvePort(open);
    };
    socket.setTimeout(1000);
    socket.once("connect", () => done(true));
    socket.once("timeout", () => done(false));
    socket.once("error", () => done(false));
  });
}

function stopManagedProcess(port, expectedCommand, pidFile) {
  if (process.platform === "win32") {
    const candidatePids = new Set(listenerPids(port));
    const savedPid = readPidFile(pidFile);
    if (savedPid) candidatePids.add(savedPid);

    let stopped = false;
    for (const pid of candidatePids) {
      const cmd = processCommandLine(pid);
      // 后端用 java @argfile 启动时，进程命令行只有 java.exe 与 argfile 路径；
      // worktree 归属要从 argfile 内容判断，不能因为命令行不含项目路径就跳过。
      const backendArgFileOwned =
        port === BACKEND_PORT &&
        commandUsesArgFile(cmd, backendArgFile());
      const worktreeMatch =
        cmd.includes(PROJECT_DIR) || backendArgFileOwned;
      if (!worktreeMatch || !expectedCommand.test(cmd)) continue;
      log(`释放端口 ${port}（停止本项目 PID ${pid}）`);
      spawnSync("taskkill", ["/F", "/PID", pid], { stdio: "ignore" });
      stopped = true;
    }
    return stopped;
  } else {
    let stopped = false;
    const candidatePids = new Set(listenerPids(port).map(String));
    const savedPid = readPidFile(pidFile);
    if (savedPid) candidatePids.add(String(savedPid));
    for (const pid of candidatePids) {
      const cmd = processCommandLine(pid);
      if (!cmd.includes(PROJECT_DIR) || !expectedCommand.test(cmd)) continue;
      spawnSync("kill", ["-9", pid], { stdio: "ignore" });
      stopped = true;
    }
    return stopped;
  }
}

function stopStack() {
  log(`清理：停止后端 ${BACKEND_PORT} 和前端 ${FRONTEND_PORT} 端口进程`);
  if (MANAGED_BACKEND_CONTAINER) {
    spawnSync("docker", ["rm", "-f", MANAGED_BACKEND_CONTAINER], {
      stdio: "ignore",
    });
    MANAGED_BACKEND_CONTAINER = null;
  }
  if (!stopManagedProcess(BACKEND_PORT, /java(?:\.exe)?/i, BACKEND_PID_FILE)) {
    log(`后端端口 ${BACKEND_PORT} 没有可清理的本项目进程`);
  }
  if (
    !stopManagedProcess(
      FRONTEND_PORT,
      /[\\/]frontend[\\/]+node_modules[\\/]+vite[\\/]+bin[\\/]+vite\.js/i,
      FRONTEND_PID_FILE,
    )
  ) {
    log(`前端端口 ${FRONTEND_PORT} 没有可清理的本项目进程`);
  }
  clearTmp();
}

function clearTmp() {
  rmSync(TMP_DIR, {
    recursive: true,
    force: true,
    maxRetries: 10,
    retryDelay: 1000,
  });
}

function readManagedFrontendPort() {
  if (!existsSync(FRONTEND_PORT_FILE)) return null;
  const port = readFileSync(FRONTEND_PORT_FILE, "utf8").trim();
  return /^\d+$/.test(port) ? port : null;
}

// Linux/WSL 原生受管起栈。
// scripts/start-all.sh 是为「Windows 宿主 + Git Bash」写的：它要 mvn.cmd、cmd.exe、
// powershell.exe，在纯 WSL 里全都不可用。这里直接跑已构建的 fat jar + vite dev，
// 语义与受管模式一致（临时 SQLite、随机/空闲端口、跑完清理）。
function findFatJar() {
  const targetDir = join(PROJECT_DIR, "backend", "core", "target");
  if (!existsSync(targetDir)) return null;
  const jar = readdirSync(targetDir).find((f) => f.endsWith("-exec.jar"));
  return jar ? join(targetDir, jar) : null;
}

async function firstFreePort(start = 8080, tries = 40) {
  for (let port = start; port < start + tries; port += 1) {
    if (!(await isPortOpen(port))) return port;
  }
  return start;
}

function spawnDetached(cmd, args, options) {
  const child = spawn(cmd, args, { detached: true, stdio: "ignore", ...options });
  child.unref();
  return child;
}

async function waitForPort(port, label, timeoutMs = 240_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (await isPortOpen(port)) return;
    await new Promise((r) => setTimeout(r, 1000));
  }
  throw new Error(`${label} 端口 ${port} 在 ${timeoutMs / 1000}s 内未监听`);
}

async function startLinuxStack(dbPath) {
  const jar = findFatJar();
  if (!jar) {
    throw new Error(
      "未找到 fat jar（backend/core/target/*-exec.jar）；请先 mvn -pl core -am package -DskipTests",
    );
  }

  const backendPort = await firstFreePort(8080);
  const frontendPort = await firstFreePort(backendPort + 1);
  mkdirSync(dirname(FRONTEND_PORT_FILE), { recursive: true });
  mkdirSync(dirname(BACKEND_PID_FILE), { recursive: true });
  mkdirSync(dirname(FRONTEND_PID_FILE), { recursive: true });

  BACKEND_PORT = String(backendPort);
  BACKEND_URL = `http://localhost:${backendPort}`;
  process.env.E2E_BACKEND_URL = BACKEND_URL;
  startLinuxBackend(jar, dbPath, backendPort);
  await waitForPort(backendPort, "后端");

  log(`起前端（Vite dev，端口 ${frontendPort}）`);
  const viteCli = join(FRONTEND_DIR, "node_modules", "vite", "bin", "vite.js");
  if (!existsSync(viteCli)) {
    throw new Error(`未找到 Vite CLI: ${viteCli}（先 cd frontend && npm ci）`);
  }
  const frontend = spawnDetached(process.execPath, [
    viteCli,
    "--port",
    String(frontendPort),
    "--strictPort",
  ], {
    cwd: FRONTEND_DIR,
    env: {
      ...process.env,
      VITE_PROXY_TARGET: `http://127.0.0.1:${backendPort}`,
    },
  });
  writeFileSync(FRONTEND_PID_FILE, String(frontend.pid));
  await waitForPort(frontendPort, "前端");

  writeFileSync(FRONTEND_PORT_FILE, String(frontendPort));
  log(`栈已起：后端 :${backendPort}，前端 :${frontendPort}，DB=${dbPath}`);
}

/**
 * Linux 受管模式的后端：优先本机 java，没有就退回 docker。
 * WSL 里通常没装 JDK（系统包管理器要 sudo 密码），但 Docker 是齐的；
 * 容器用 --network host，宿主 localhost:8080 语义与原生起栈一致。
 */
function startLinuxBackend(jar, dbPath, backendPort) {
  const javaBin = process.env.JAVA_HOME
    ? join(process.env.JAVA_HOME, "bin", "java")
    : "java";
  const hasJava =
    (process.env.JAVA_HOME && existsSync(javaBin)) ||
    (spawnSync("sh", ["-c", "command -v java"], { encoding: "utf8" }).status === 0);

  if (hasJava) {
    log(`起后端（本机 java）: ${javaBin} -jar ${jar} --server.port=${backendPort}`);
    const backend = spawnDetached(javaBin, [
      "-Xms256m",
      "-Xmx1024m",
      `-Dspring.datasource.url=jdbc:sqlite:${dbPath}`,
      "-jar",
      jar,
      `--server.port=${backendPort}`,
    ], {
      // game-platform.plugin.plugins-dir 相对工作目录（./plugins），
      // 必须在 backend/ 下起，否则插件目录为空 —— 插件卡片/子应用用例会全挂。
      cwd: join(PROJECT_DIR, "backend"),
    });
    writeFileSync(BACKEND_PID_FILE, String(backend.pid));
    return;
  }

  if (spawnSync("sh", ["-c", "command -v docker"], { encoding: "utf8" }).status !== 0) {
    throw new Error(
      "WSL 里既没有 java 也没有 docker，无法起后端；装 JDK17 或 Docker 后重跑",
    );
  }
  const dockerImage = process.env.E2E_BACKEND_IMAGE ?? "eclipse-temurin:17-jre";
  const name = `gpm-e2e-managed-backend`;
  spawnSync("docker", ["rm", "-f", name], { stdio: "ignore" });
  const dbDir = dirname(dbPath);
  const dbFile = basename(dbPath);
  log(
    `起后端（docker ${dockerImage}，--network host）: 端口 ${backendPort}，DB=${dbPath}`,
  );
  const r = spawnSync(
    "docker",
    [
      "run",
      "-d",
      "--rm",
      "--name",
      name,
      "--network",
      "host",
      "-v",
      `${jar}:/app/app.jar:ro`,
      "-w",
      "/app",
      "-v",
      `${dbDir}:/data`,
      "-v",
      `${join(PROJECT_DIR, "backend", "plugins")}:/app/plugins:ro`,
      "-v",
      "/var/run/docker.sock:/var/run/docker.sock",
      "-e",
      "GAME_PLATFORM_DOCKER_HOST=unix:///var/run/docker.sock",
      dockerImage,
      "java",
      "-Xms256m",
      "-Xmx1024m",
      `-Dspring.datasource.url=jdbc:sqlite:/data/${dbFile}`,
      "-jar",
      "/app/app.jar",
      `--server.port=${backendPort}`,
    ],
    { encoding: "utf8" },
  );
  if (r.status !== 0) {
    throw new Error(
      `docker run 后端失败: ${(r.stderr || r.stdout || "").trim()}\n  remediation: 确认镜像 ${dockerImage} 存在（可 E2E_BACKEND_IMAGE 覆盖）`,
    );
  }
  MANAGED_BACKEND_CONTAINER = name;
  writeFileSync(BACKEND_PID_FILE, "");
}

function optimizeViteDependencies() {
  const viteCli = join(FRONTEND_DIR, "node_modules", "vite", "bin", "vite.js");
  if (!existsSync(viteCli)) {
    throw new Error(`未找到 Vite CLI: ${viteCli}`);
  }
  log("预构建 Vite 依赖...");
  const r = run(process.execPath, [viteCli, "optimize", "--force"], {
    cwd: FRONTEND_DIR,
  });
  if (r.status !== 0) {
    throw new Error(`Vite 依赖预构建失败，退出码 ${r.status}`);
  }
}

async function startStack() {
  // 受管模式自行选端口；不要杀 3000 上的 WSL 转发或其他应用。
  stopManagedProcess(BACKEND_PORT, /java(?:\.exe)?/i, BACKEND_PID_FILE);
  clearTmp();
  // Vite 依赖预构建缓存在依赖或浏览器状态变化后可能留下失效 chunk，
  // Wujie 跨路由加载时会表现为入口 HTML 已返回但 vendor chunk 永不响应。
  // 缓存可安全重建，受管 E2E 每次从干净版本开始。
  rmSync(VITE_CACHE_DIR, { recursive: true, force: true });
  log("已清理 Vite 依赖缓存");
  optimizeViteDependencies();
  mkdirSync(TMP_DIR, { recursive: true });
  const dbPath = join(TMP_DIR, `e2e-${Date.now()}.sqlite`).replaceAll(
    "\\",
    "/",
  );
  process.env.E2E_DB_PATH = dbPath;

  const skipCompile =
    process.env.E2E_FAST === "1" &&
    existsSync(join(PROJECT_DIR, "backend/core/target/cp.txt"));
  if (skipCompile) {
    log("E2E_FAST=1：跳过 mvn 编译");
  } else {
    log("编译后端（增量）...");
  }

  if (process.platform === "win32") {
    const backendArgs = [
      "-NoProfile",
      "-NonInteractive",
      "-ExecutionPolicy",
      "Bypass",
      "-File",
      join(PROJECT_DIR, "backend/scripts/rebuild-restart.ps1"),
      "-DbPath",
      dbPath,
    ];
    if (skipCompile) backendArgs.push("-SkipCompile");
    log(`起后端: pwsh ${backendArgs.join(" ")}`);
    const backend = run("pwsh", backendArgs);
    if (backend.status !== 0) {
      throw new Error(
        `后端启动脚本退出码 ${backend.status}，详见 backend/logs/application.log`,
      );
    }

    const frontendArgs = [
      "-NoProfile",
      "-NonInteractive",
      "-ExecutionPolicy",
      "Bypass",
      "-File",
      join(PROJECT_DIR, "frontend/scripts/rebuild-restart.ps1"),
      "-Port",
      "0",
    ];
    log(`起前端: pwsh ${frontendArgs.join(" ")}`);
    const frontend = run("pwsh", frontendArgs);
    if (frontend.status !== 0) {
      throw new Error(
        `前端启动脚本退出码 ${frontend.status}，详见 frontend/logs/frontend.log`,
      );
    }
  } else {
    await startLinuxStack(dbPath);
  }

  const actualFrontendPort = readManagedFrontendPort();
  if (!actualFrontendPort) {
    throw new Error(
      "启动脚本未写入 logs/frontend.port，无法确定 E2E 前端地址",
    );
  }
  FRONTEND_PORT = actualFrontendPort;
  BASE_URL = `http://localhost:${actualFrontendPort}`;
  process.env.E2E_BASE_URL = BASE_URL;
  return dbPath;
}

// 整轮分组：保序执行（无主机用例先行，部署腿最后——插件"零实例"用例依赖未部署状态）
const ROUND_GROUPS = [
  {
    name: "冒烟与导航",
    paths: ["e2e/infra", "e2e/main-app/auth", "e2e/main-app/workspace"],
  },
  {
    name: "无主机页面组",
    paths: [
      "e2e/main-app/games",
      "e2e/main-app/server-browser",
      "e2e/main-app/system",
      "e2e/main-app/tasks",
      "e2e/main-app/plugins",
    ],
  },
  { name: "主机纳管", paths: ["e2e/main-app/host"] },
  { name: "容器认领", paths: ["e2e/main-app/docker/adopt-container.spec.js"] },
  {
    name: "实例生命周期 l4d2",
    paths: ["e2e/main-app/instance/lifecycle.spec.js"],
  },
  { name: "插件子应用 l4d2", paths: ["e2e/plugins/l4d2"] },
  {
    name: "dst/sdtd 演练腿",
    paths: ["e2e/main-app/instance/drill-legs.spec.js"],
  },
];

/**
 * 预设分组：只做路径挑选，不另起一套编排。
 * `smoke` = 整轮里前两组（冒烟与导航 + 无主机页面组），这两组不依赖
 * `E2E_TEST_HOST_*`，因此能在没有 WSL / SSH 目标的托管 runner 上跑。
 *
 * 例外：`e2e/main-app/plugins` 断言"l4d2 插件卡片已启动"，而插件 JAR 是
 * gitignored 的构建产物（backend/plugins/*.jar）。干净 checkout 里没有它，
 * 想把这条也跑起来得先构建 124MB 的 l4d2 插件，与"不保留重依赖"冲突。
 * 因此 CI 默认排除该目录，本地验证插件时需要时加
 * `E2E_SMOKE_INCLUDE_PLUGINS=1`。
 */
const SMOKE_PATHS = ROUND_GROUPS.slice(0, 2).flatMap((group) => group.paths);
const GROUP_PRESETS = {
  smoke:
    process.env.E2E_SMOKE_INCLUDE_PLUGINS === "1"
      ? SMOKE_PATHS
      : SMOKE_PATHS.filter((path) => !path.endsWith("/plugins")),
};

function runPlaywright(args, opts = {}) {
  const { env: extraEnv, ...runOpts } = opts;
  return run(
    process.execPath,
    ["node_modules/@playwright/test/cli.js", "test", ...args],
    {
      cwd: FRONTEND_DIR,
      env: {
        ...process.env,
        E2E_BASE_URL: BASE_URL,
        E2E_BACKEND_URL: BACKEND_URL,
        // 让 playwright.config.js 额外挂一个 json reporter
        E2E_JSON_REPORT: SINGLE_JSON_REPORT,
        ...extraEnv,
      },
      ...runOpts,
    },
  );
}

function runPlaywrightRoundGroup(paths, index) {
  // CLI 的 --reporter 会整体覆盖 config 里的 reporter，所以这里显式带上 json，
  // 并用 Playwright 自己的 env 变量指定落点（json reporter 只认这两个变量）。
  return runPlaywright(
    [...paths, "--reporter=list,blob,json"],
    {
      env: {
        PLAYWRIGHT_BLOB_OUTPUT_DIR: ROUND_BLOB_DIR,
        PLAYWRIGHT_BLOB_OUTPUT_NAME: `report-group-${index}.zip`,
        PWTEST_BLOB_DO_NOT_REMOVE: "1",
        PLAYWRIGHT_JSON_OUTPUT_DIR: ROUND_JSON_DIR,
        PLAYWRIGHT_JSON_OUTPUT_NAME: `group-${index}.json`,
      },
      stdio: ["ignore", "pipe", "inherit"],
      encoding: "utf8",
    },
  );
}

function mergeRoundReport() {
  const result = run(
    process.execPath,
    [
      "node_modules/@playwright/test/cli.js",
      "merge-reports",
      "--reporter=html",
      ROUND_BLOB_DIR,
    ],
    {
      cwd: FRONTEND_DIR,
      env: {
        ...process.env,
        PLAYWRIGHT_HTML_OUTPUT_DIR: join(E2E_DIR, ".report"),
        PLAYWRIGHT_HTML_OPEN: "never",
      },
      stdio: "inherit",
    },
  );
  if (result.status !== 0) {
    throw new Error(`整轮 HTML 报告合并失败，退出码 ${result.status}`);
  }
}

function parseSummary(output) {
  if (typeof output !== "string") {
    return { passed: 0, failed: 0, skipped: 0, didNotRun: 0 };
  }
  const pick = (re) => {
    const m = output.match(re);
    return m ? Number(m[1]) : 0;
  };
  return {
    passed: pick(/(\d+)\s+passed/),
    failed: pick(/(\d+)\s+failed/),
    skipped: pick(/(\d+)\s+skipped/),
    didNotRun: pick(/(\d+)\s+did not run/),
    interrupted:
      /interrupted|Timed out waiting for/.test(output) &&
      !/failed/.test(output),
  };
}

async function runRound() {
  const startedAt = Date.now();
  const deadline =
    Date.now() + Number(process.env.E2E_ROUND_TIMEOUT ?? 150) * 60_000;
  const tally = { passed: 0, failed: 0, skipped: 0, didNotRun: 0 };
  /** 每组的 JSON 报告路径，供最终 summary 聚合 */
  const groupReports = [];
  /** 看门狗超时跳过的分组，summary 里要显式记 SKIP */
  const skippedGroups = [];
  rmSync(ROUND_BLOB_DIR, {
    recursive: true,
    force: true,
    maxRetries: 10,
    retryDelay: 1000,
  });
  rmSync(ROUND_JSON_DIR, { recursive: true, force: true, maxRetries: 10 });
  mkdirSync(ROUND_BLOB_DIR, { recursive: true });
  mkdirSync(ROUND_JSON_DIR, { recursive: true });
  for (const [index, group] of ROUND_GROUPS.entries()) {
    if (Date.now() > deadline) {
      log(`整轮看门狗超时，跳过剩余分组：${group.name}`);
      tally.didNotRun += 1; // 以分组数计的未执行标记
      skippedGroups.push({
        name: group.name,
        reason: `整轮看门狗超时（E2E_ROUND_TIMEOUT=${process.env.E2E_ROUND_TIMEOUT ?? 150} 分钟）`,
      });
      continue;
    }
    log(`—— 分组[${group.name}]开始 ——`);
    // 管道捕获以便聚合；分组结束后回显完整输出保持可见性
    const r = runPlaywrightRoundGroup(group.paths, index + 1);
    if (r.stdout) process.stdout.write(r.stdout);
    const status = r.status ?? 1;
    groupReports.push({
      name: group.name,
      jsonPath: join(ROUND_JSON_DIR, `group-${index + 1}.json`),
    });
    const summary = parseSummary(r.stdout ?? "");
    tally.passed += summary.passed;
    tally.failed += summary.failed;
    tally.skipped += summary.skipped;
    tally.didNotRun += summary.didNotRun;
    log(
      `分组[${group.name}]结束：退出码 ${status}，+${summary.passed} 通过 / +${summary.failed} 失败 / +${summary.skipped} 跳过`,
    );
    const groupOk =
      status === 0 && summary.failed === 0 && summary.didNotRun === 0;
    check(
      `分组[${group.name}]`,
      groupOk,
      `exit=${status}, passed=${summary.passed}, failed=${summary.failed}, skipped=${summary.skipped}, didNotRun=${summary.didNotRun}`,
      groupOk
        ? undefined
        : `查看 e2e/.artifacts 对应用例的 error-context.md、截图与 trace，并重跑该分组`,
    );
  }

  log("========== 整轮结果 ==========");
  log(
    `总数 ${tally.passed + tally.failed + tally.skipped} = 通过 ${tally.passed} + 失败 ${tally.failed} + 跳过 ${tally.skipped}` +
      (tally.didNotRun ? `（另有 ${tally.didNotRun} 项未执行）` : ""),
  );
  try {
    mergeRoundReport();
    log(`整轮 HTML 报告已生成: ${join(E2E_DIR, ".report", "index.html")}`);
  } catch (error) {
    check(
      "整轮 HTML 报告",
      false,
      error.message,
      "检查 frontend/e2e/.tmp/round-blobs 是否包含各组 blob 报告",
    );
    tally.failed += 1;
  }
  const verdict = tally.failed === 0 && tally.didNotRun === 0 ? "PASS" : "FAIL";
  check(
    "整轮通过判定（除显式 SKIP 外全部用例通过 = PASS）",
    verdict === "PASS",
    `passed=${tally.passed}, failed=${tally.failed}, skipped=${tally.skipped}, didNotRun=${tally.didNotRun}`,
    verdict === "PASS"
      ? undefined
      : "先按失败分组重跑定位；环境类问题查看上方 [CHECK][FAIL] 的实际值与 remediation",
  );
  log(`HTML 报告: npm run e2e:report`);
  // 票 03：整轮同样落盘，含分组粒度
  finalizeSummary({
    reports: groupReports,
    skippedGroups,
    mode: ATTACH ? "attach" : "managed",
    executor: process.platform === "win32" ? "local" : "wsl",
    startedAt,
    exitCode: verdict === "PASS" ? 0 : 1,
  });
  return verdict === "PASS" ? 0 : 1;
}

async function main() {
  const startedAt = Date.now();
  // 上一轮的 summary 必须清掉：否则本轮崩溃时会被误读成"最新结果"
  rmSync(LAST_RUN_DIR, { recursive: true, force: true, maxRetries: 3 });
  mkdirSync(LAST_RUN_DIR, { recursive: true });
  if (ATTACH) {
    log(`附着模式：直接对 ${BASE_URL} 跑用例（不起栈、不清理）`);
    await waitForBackendLogin(BACKEND_URL);
    await waitForHttp(`${BASE_URL}/`, "前端");
  } else {
    await startStack();
    await waitForBackendLogin(BACKEND_URL);
    await waitForHttp(`${BASE_URL}/`, "前端");
  }

  if (ROUND) {
    return runRound();
  }

  if (GROUP) {
    if (!GROUP_PRESETS[GROUP]) {
      check(
        "E2E 分组参数",
        false,
        `未知分组 "${GROUP}"`,
        `可用分组: ${Object.keys(GROUP_PRESETS).join(", ")}`,
      );
      return 1;
    }
    if (PLAYWRIGHT_ARGS.length > 0) {
      check(
        "E2E 分组参数",
        false,
        `--group 与显式 Playwright 参数不能同时使用: ${PLAYWRIGHT_ARGS.join(" ")}`,
        "只用 --group <name>，需要细粒度时直接传 spec 路径",
      );
      return 1;
    }
    log(`分组模式：${GROUP} → ${GROUP_PRESETS[GROUP].join(", ")}`);
  }

  log("执行 Playwright 用例...");
  // Windows 下 npx 是 .cmd，spawn 不带 shell 会静默失败 —— 直接用 node 调 CLI 入口
  const resolvedArgs = GROUP ? GROUP_PRESETS[GROUP] : PLAYWRIGHT_ARGS;
  const r = runPlaywright(resolvedArgs, {
    stdio: ["ignore", "pipe", "inherit"],
    encoding: "utf8",
  });
  if (r.stdout) process.stdout.write(r.stdout);
  const status = r.status ?? 1;
  const summary = parseSummary(r.stdout ?? "");
  const verdict =
    status === 0 && summary.failed === 0 && summary.didNotRun === 0
      ? "PASS"
      : "FAIL";
  check(
    "Playwright 用例通过判定（除显式 SKIP 外全部通过 = PASS）",
    verdict === "PASS",
    `exit=${status}, passed=${summary.passed}, failed=${summary.failed}, skipped=${summary.skipped}, didNotRun=${summary.didNotRun}`,
    verdict === "PASS"
      ? undefined
      : "查看 e2e/.artifacts 对应用例的 error-context.md、截图与 trace；环境类问题查看上方 [CHECK][FAIL] 的 remediation",
  );
  log(`HTML 报告: npm run e2e:report`);
  // 票 03：结果落盘（失败也落，写盘异常不影响退出码）
  finalizeSummary({
    reports: [{ jsonPath: SINGLE_JSON_REPORT }],
    mode: ATTACH ? "attach" : "managed",
    executor: process.platform === "win32" ? "local" : "wsl",
    startedAt,
    exitCode: status,
  });
  return verdict === "PASS" ? 0 : 1;
}

let exitCode = 1;
const runStartedAt = Date.now();
try {
  exitCode = await main();
} catch (err) {
  check(
    "E2E runner 执行",
    false,
    err.message,
    "查看 logs/backend.log、logs/frontend.log 与上方失败检查点；确认端口脚本已启动对应进程",
  );
  // 起栈阶段就挂了也必须留痕：否则 summary 缺失会被误读成"没跑过"而不是"起不来"
  finalizeSummary({
    reports: [{ jsonPath: SINGLE_JSON_REPORT }],
    mode: ATTACH ? "attach" : "managed",
    executor: process.platform === "win32" ? "local" : "wsl",
    startedAt: runStartedAt,
    exitCode: 1,
    runnerError: err.message,
  });
} finally {
  if (!ATTACH) stopStack();
}
process.exit(exitCode);
