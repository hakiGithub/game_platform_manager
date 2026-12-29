#!/usr/bin/env python3
"""Refresh LinuxGSM Docker game metadata from the upstream sources.

The Docker image exposes one tag per row of LinuxGSM's serverlist.csv.  Ports are
not stored in the image, so the official LinuxGSM server pages are the source
for each game's default port table.

Generated files own only the standard LinuxGSM-only metadata shape.  Hand-written
metadata (multi-deploy games, custom compose templates, config schemas, etc.) is
left untouched.  `mcb` is intentionally excluded to preserve the deliberate
removal of the old Minecraft Bedrock metadata (see docs/plugins.md; Bedrock has
no plugin yet and plugin-minecraft only covers the Java edition).

Existing `game.description` values are preserved when regenerating, so curated
game introductions survive a refresh; brand-new entries fall back to a generic
default description until an introduction is written.

Requirements: Python 3.10+, requests, beautifulsoup4, PyYAML.

Usage:
    python scripts/refresh_linuxgsm_metadata.py
    python scripts/refresh_linuxgsm_metadata.py --check
    python scripts/refresh_linuxgsm_metadata.py --cache-dir .cache/linuxgsm
"""

from __future__ import annotations

import argparse
import concurrent.futures
import csv
import io
import json
import shutil
import subprocess
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable

import requests
import yaml
from bs4 import BeautifulSoup


REPO_ROOT = Path(__file__).resolve().parents[1]
GAMES_DIR = REPO_ROOT / "backend/core/src/main/resources/games"
ICONS_DIR = REPO_ROOT / "frontend/public/icons"

SERVERLIST_URL = (
    "https://raw.githubusercontent.com/GameServerManagers/LinuxGSM/master/"
    "lgsm/data/serverlist.csv"
)
SITE_URL = "https://linuxgsm.com/servers/{server}/"
ICON_URL = (
    "https://raw.githubusercontent.com/GameServerManagers/LinuxGSM/master/"
    "lgsm/data/gameicons/{tag}-icon.png"
)
DOCKER_REPO = "gameservermanagers/gameserver"

# Keep this in sync with docs/plugins.md ("已知边界"): the old mcb.yml had wrong
# ports and was deliberately removed; plugin-minecraft only covers Java edition.
EXCLUDED_TAGS = {
    "mcb": "Minecraft Bedrock metadata intentionally removed; see docs/plugins.md",
}

# Metadata keys owned by the generator.  Files with any additional top-level key
# are hand-maintained and must not be overwritten.
GENERATED_KEYS = {
    "code",
    "name",
    "description",
    "version",
    "icon",
    "deployTypes",
    "defaultPorts",
    "linuxgsmDocker",
}

# LinuxGSM website row label -> defaultPorts key.  Keep keys camelCase because
# the deploy wizard renders them directly (e.g. sourceTV, battleEye).
PORT_KEYS = {
    "Game": "game",
    "Query": "query",
    "RCON": "rcon",
    "Client": "steam",
    "Steam": "steam",
    "SourceTV": "sourceTV",
    "HTTP": "http",
    "HTTPS": "https",
    "Web Interface": "web",
    "Voice": "voice",
    "Voice (unused)": "voiceUnused",
    "BattleEye": "battleEye",
    "LAN Discovery": "lanDiscovery",
    "LAN Beacon": "lanBeacon",
    "LAN": "lan",
    "RAW UDP Socket": "rawUdp",
    "Raw UDP": "rawUdp",
    "Query Steam": "querySteam",
    "Query - Steam": "querySteam",
    "Query - Unreal 2": "queryUnreal2",
    "Query - Gamespy": "queryGamespy",
    "Query (SSH)": "querySsh",
    "Query (http)": "queryHttp",
    "Query (https)": "queryHttps",
    "Game: Server": "game",
    "Game: Master": "gameMaster",
    "Steam: Auth": "steamAuth",
    "Game+400": "gamePlus400",
    "Game+2": "gamePlus2",
    "Beacon": "beacon",
    "Mod Server": "modServer",
    "API": "api",
    "Server API": "serverApi",
    "Telnet": "telnet",
    "ReliableMessaging": "reliableMessaging",
    "Files": "files",
    "File Transfer": "file",
    "Shutdown": "shutdown",
    "Queue": "queue",
    "Signalling": "signalling",
    "RMI": "rmi",
    "RMI Registry": "rmiRegistry",
    "Unknown": "unknown",
    "App": "app",
}


@dataclass(frozen=True)
class UpstreamGame:
    tag: str
    server: str
    name: str
    os: str


def _curl_fetch(url: str, timeout: int) -> bytes:
    """Fetch through curl, which uses the native OS trust store."""
    curl = shutil.which("curl")
    if not curl:
        raise RuntimeError("请求需要 curl 回退，但 PATH 中找不到 curl")
    completed = subprocess.run(
        [
            curl,
            "-fsSL",
            "--retry",
            "3",
            "--retry-delay",
            "2",
            "--connect-timeout",
            "10",
            "--max-time",
            str(timeout),
            url,
        ],
        capture_output=True,
        check=False,
    )
    if completed.returncode != 0:
        detail = completed.stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"curl 请求失败（exit={completed.returncode}）: {url}: {detail}")
    return completed.stdout


def request(session: requests.Session, url: str, *, timeout: int = 30) -> bytes:
    # curl uses the native OS trust store and proved more reliable against the
    # LinuxGSM site's CDN; fall back to requests only when curl is unavailable.
    if shutil.which("curl"):
        return _curl_fetch(url, timeout)
    last_error: Exception | None = None
    for attempt in range(4):
        try:
            response = session.get(url, timeout=timeout)
            response.raise_for_status()
            return response.content
        except requests.RequestException as exc:  # retry transient CDN/network errors
            last_error = exc
            if attempt < 3:
                time.sleep(1.5 * (attempt + 1))
    raise RuntimeError(f"请求失败: {url}: {last_error}")


def load_cached_or_fetch(
    session: requests.Session, cache_dir: Path | None, key: str, url: str
) -> bytes:
    if cache_dir is not None:
        cached = cache_dir / key
        if cached.is_file() and cached.stat().st_size > 0:
            return cached.read_bytes()
    body = request(session, url)
    if cache_dir is not None:
        target = cache_dir / key
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(body)
    return body


def load_serverlist(
    session: requests.Session, cache_dir: Path | None
) -> list[UpstreamGame]:
    raw = load_cached_or_fetch(
        session, cache_dir, "serverlist.csv", SERVERLIST_URL
    ).decode("utf-8-sig")
    rows = csv.DictReader(io.StringIO(raw))
    games: list[UpstreamGame] = []
    for row in rows:
        tag = row["shortname"].strip()
        if not tag:
            continue
        games.append(
            UpstreamGame(
                tag=tag,
                server=row["gameservername"].strip(),
                name=row["gamename"].strip(),
                os=row.get("os", "").strip(),
            )
        )
    if not games:
        raise RuntimeError("LinuxGSM serverlist.csv 为空")
    if len({g.tag for g in games}) != len(games):
        raise RuntimeError("LinuxGSM serverlist.csv 存在重复 shortname")
    return games


def load_game_page(
    session: requests.Session, cache_dir: Path | None, game: UpstreamGame
) -> str:
    url = SITE_URL.format(server=game.server)
    return load_cached_or_fetch(
        session, cache_dir, f"servers/{game.server}.html", url
    ).decode("utf-8")


def parse_ports(html: str, tag: str) -> dict[str, int]:
    soup = BeautifulSoup(html, "html.parser")
    table = soup.select_one("table.ports-table")
    if table is None:
        raise RuntimeError(f"{tag}: 官方页面缺少 ports-table")

    rows: list[tuple[str, int]] = []
    for tr in table.select("tr"):
        label_cell = tr.find("th", attrs={"scope": "row"})
        code = tr.find("code")
        if label_cell is None or code is None:
            continue
        value = code.get_text(strip=True)
        if not value.isdigit():
            continue
        rows.append((label_cell.get_text(" ", strip=True), int(value)))
    if not rows:
        raise RuntimeError(f"{tag}: 官方页面端口表为空")

    labels = {label for label, _ in rows}
    ports: dict[str, int] = {}
    for label, port in rows:
        if label not in PORT_KEYS:
            raise RuntimeError(f"{tag}: 未映射的端口标签 {label!r}（请更新 PORT_KEYS）")
        key = PORT_KEYS[label]
        # Most games call the client port Steam.  When a game has both (mcv),
        # keep Steam and expose the separate Client row as client.
        if label == "Client" and "Steam" in labels:
            key = "client"
        if key in ports:
            raise RuntimeError(f"{tag}: 端口键冲突 {key!r}（{label}）")
        ports[key] = port

    # plugin-sdtd treats portConfig.rcon as the 7 Days to Die web API port
    # (8081).  The website now labels that port Telnet, so preserve the platform
    # contract instead of renaming it.
    if tag == "sdtd":
        ports = {
            "game": 26900,
            "gamePlus2": 26902,
            "query": 26900,
            "web": 8080,
            "rcon": 8081,
        }
    return ports


def yaml_scalar(value: str) -> str:
    """Use the same plain-or-double-quoted style as the existing metadata."""
    dumped = yaml.safe_dump(
        {"value": value}, allow_unicode=True, sort_keys=False, width=10**9
    )
    scalar = dumped.removeprefix("value: ").removesuffix("\n")
    if scalar.startswith(("'", '"')):
        return json.dumps(value, ensure_ascii=False)
    return value


def render_metadata(
    game: UpstreamGame,
    ports: dict[str, int],
    icon: str,
    *,
    newline: str,
    existing_description: str | None = None,
) -> str:
    default_description = f"{game.name} 游戏服务端（基于 LinuxGSM Docker 部署）"
    # 保留已有人工撰写的游戏介绍，仅新条目使用默认描述
    description = (existing_description or "").strip() or default_description
    lines = [
        "game:",
        f"  code: {game.tag}",
        f"  name: {yaml_scalar(game.name)}",
        f"  description: {yaml_scalar(description)}",
        '  version: "latest"',
        f"  icon: {icon}",
        "",
        "  # 支持的部署方式",
        "  deployTypes:",
        "    - linuxgsm-docker",
        "",
        "  # 默认端口",
        "  defaultPorts:",
    ]
    for key, port in ports.items():
        lines.append(f"    {key}: {port}")
    if game.tag == "sdtd":
        lines.extend(
            [
                "    # 官方页面将 8081 标为 Telnet；plugin-sdtd 沿用 rcon 键读取该 Web API 端口",
            ]
        )
    lines.extend(
        [
            "",
            "  # LinuxGSM Docker部署配置",
            f"  # 基于 {DOCKER_REPO}:{game.tag} 镜像",
            "  # 参考: https://github.com/GameServerManagers/docker-gameserver",
            f"  # 特点: 容器内置 LinuxGSM 和 {game.server} 脚本，以 linuxgsm 用户运行，数据持久化在 /data",
            "  linuxgsmDocker:",
            f"    shortname: {game.server}",
            f"    imageRepo: {DOCKER_REPO}",
            f"    imageTag: {game.tag}",
            "    composeTemplate: |",
            "      services:",
            f"        {game.server}:",
            f"          image: ${{IMAGE_REPO:-{DOCKER_REPO}}}:${{IMAGE_TAG:-{game.tag}}}",
            f"          container_name: ${{CONTAINER_NAME:-{game.server}-lgsm}}",
            "          network_mode: host",
            "          restart: unless-stopped",
            "          volumes:",
            f"            - ${{DATA_VOLUME:-{game.tag}-lgsm-data}}:/data",
            "            - /etc/localtime:/etc/localtime:ro",
            "          environment:",
            f"            - LGSM_GAMESERVERNAME={game.server}",
            "",
            "    variables:",
            "      - name: CONTAINER_NAME",
            "        label: 容器名称",
            "        type: string",
            f'        defaultValue: "{game.server}-lgsm"',
            "        required: false",
            "        description: Docker 容器名称",
            "        hidden: true",
            "      - name: IMAGE_REPO",
            "        label: 镜像仓库",
            "        type: string",
            f'        defaultValue: "{DOCKER_REPO}"',
            "        required: false",
            "        description: LinuxGSM Docker 镜像仓库",
            "        hidden: true",
            "      - name: IMAGE_TAG",
            "        label: 镜像标签",
            "        type: string",
            f'        defaultValue: "{game.tag}"',
            "        required: false",
            "        description: 镜像标签（即 LinuxGSM 游戏服务器简称）",
            "        hidden: true",
            "      - name: DATA_VOLUME",
            "        label: 数据卷名",
            "        type: string",
            f'        defaultValue: "{game.tag}-lgsm-data"',
            "        required: false",
            "        description: 数据持久化卷名（挂载到容器 /data）",
            "        hidden: true",
            "",
            "    namedVolumes:",
            f"      - {game.tag}-lgsm-data",
            "",
        ]
    )
    return newline.join(lines)


def read_game(path: Path) -> dict:
    data = yaml.safe_load(path.read_text(encoding="utf-8"))
    if not isinstance(data, dict) or not isinstance(data.get("game"), dict):
        raise RuntimeError(f"无效的游戏元数据: {path}")
    return data["game"]


def managed_metadata_files() -> dict[str, Path]:
    """Return metadata files fully owned by this generator."""
    owned: dict[str, Path] = {}
    for path in sorted(GAMES_DIR.glob("*.yml")):
        game = read_game(path)
        keys = set(game)
        if keys <= GENERATED_KEYS and "linuxgsmDocker" in keys:
            owned[game["code"]] = path
    return owned


def alias_tags() -> dict[str, str]:
    """Tags already covered by hand-written metadata (l4d2 / pw / rust / vh)."""
    aliases: dict[str, str] = {}
    for path in sorted(GAMES_DIR.glob("*.yml")):
        game = read_game(path)
        if set(game) <= GENERATED_KEYS:
            continue
        docker = game.get("linuxgsmDocker")
        if not isinstance(docker, dict) or not docker.get("imageTag"):
            continue
        tag = str(docker["imageTag"])
        if tag in aliases:
            raise RuntimeError(f"多个手工元数据文件声明了同一个 LinuxGSM 镜像标签: {tag}")
        aliases[tag] = str(game["code"])
    return aliases


def find_icon(code: str, previous_icon: str | None = None) -> str | None:
    if previous_icon:
        local = REPO_ROOT / "frontend/public" / previous_icon.lstrip("/")
        if local.is_file():
            return previous_icon
    for suffix in (".png", ".jpg"):
        if (ICONS_DIR / f"{code}{suffix}").is_file():
            return f"/icons/{code}{suffix}"
    return None


def ensure_icon(
    session: requests.Session,
    game: UpstreamGame,
    *,
    check: bool,
    lgsm_dir: Path | None,
) -> str:
    icon = find_icon(game.tag)
    if icon:
        return icon
    if check:
        raise RuntimeError(f"缺少图标: {game.tag}（运行脚本下载）")
    if lgsm_dir is not None:
        local = lgsm_dir / "lgsm/data/gameicons" / f"{game.tag}-icon.png"
        if not local.is_file():
            raise RuntimeError(f"{game.tag}: 本地 LinuxGSM checkout 缺少图标 {local}")
        body = local.read_bytes()
    else:
        body = request(session, ICON_URL.format(tag=game.tag))
    if not body.startswith(b"\x89PNG\r\n\x1a\n"):
        raise RuntimeError(f"{game.tag}: 上游图标不是有效 PNG")
    ICONS_DIR.mkdir(parents=True, exist_ok=True)
    (ICONS_DIR / f"{game.tag}.png").write_bytes(body)
    return f"/icons/{game.tag}.png"


def fetch_ports(
    cache_dir: Path | None, game: UpstreamGame
) -> dict[str, int]:
    # A session per worker: requests.Session is not documented as thread-safe.
    session = requests.Session()
    session.headers.update({"User-Agent": "gpm-linuxgsm-metadata-refresh/1.0"})
    html = load_game_page(session, cache_dir, game)
    return parse_ports(html, game.tag)


def refresh(args: argparse.Namespace) -> int:
    cache_dir = Path(args.cache_dir).resolve() if args.cache_dir else None
    lgsm_dir = Path(args.lgsm_dir).resolve() if args.lgsm_dir else None
    if cache_dir is not None:
        cache_dir.mkdir(parents=True, exist_ok=True)

    session = requests.Session()
    session.headers.update({"User-Agent": "gpm-linuxgsm-metadata-refresh/1.0"})

    upstream = load_serverlist(session, cache_dir)
    by_tag = {game.tag: game for game in upstream}
    aliases = alias_tags()
    unknown_aliases = set(aliases) - set(by_tag)
    if unknown_aliases:
        raise RuntimeError(
            "手工元数据引用了已下线的 LinuxGSM 标签: " + ", ".join(sorted(unknown_aliases))
        )
    expected_tags = set(by_tag) - set(aliases) - set(EXCLUDED_TAGS)
    owned = managed_metadata_files()
    extras = sorted(set(owned) - expected_tags)

    problems: list[str] = []
    rendered: dict[str, str] = {}
    ports_cache: dict[str, dict[str, int]] = {}

    # Fetch port tables in parallel; the official site can be slow on cold cache.
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.jobs) as pool:
        futures = {
            pool.submit(fetch_ports, cache_dir, by_tag[tag]): tag
            for tag in sorted(expected_tags)
        }
        for future in concurrent.futures.as_completed(futures):
            tag = futures[future]
            ports_cache[tag] = future.result()

    for tag in sorted(expected_tags):
        game = by_tag[tag]
        previous = read_game(owned[tag]) if tag in owned else None
        icon = find_icon(tag, previous.get("icon") if previous else None)
        if icon is None:
            icon = ensure_icon(
                session, game, check=args.check, lgsm_dir=lgsm_dir
            )
        elif not icon.startswith("/icons/") or not icon.endswith((".png", ".jpg")):
            raise RuntimeError(f"{tag}: 非法的图标路径 {icon}")
        ports = ports_cache[tag]
        path = owned.get(tag, GAMES_DIR / f"{tag}.yml")
        existing_raw = path.read_bytes() if path.is_file() else b""
        newline = "\r\n" if b"\r\n" in existing_raw else "\n"
        existing_description = previous.get("description") if previous else None
        rendered[tag] = render_metadata(
            game,
            ports,
            icon,
            newline=newline,
            existing_description=existing_description,
        )
        # Guard against emitting invalid YAML or an unexpected shape.
        parsed = yaml.safe_load(rendered[tag])
        assert parsed["game"]["code"] == tag
        assert parsed["game"]["linuxgsmDocker"]["imageTag"] == tag

    if extras:
        problems.extend(
            f"待删除的已下线 LinuxGSM 元数据: {GAMES_DIR / (code + '.yml')}"
            for code in extras
        )

    if args.check:
        for tag, content in rendered.items():
            path = owned.get(tag, GAMES_DIR / f"{tag}.yml")
            if not path.is_file():
                problems.append(f"缺失元数据: {path}")
                continue
            current = path.read_bytes()
            if current != content.encode("utf-8"):
                problems.append(f"元数据不是最新: {path}")
        if problems:
            print("\n".join(problems), file=sys.stderr)
            return 1
        print(
            f"metadata is up to date: {len(rendered)} managed, "
            f"{len(aliases)} hand-written LinuxGSM aliases, "
            f"{len(EXCLUDED_TAGS)} excluded"
        )
        return 0

    created = updated = deleted = 0
    for tag, content in rendered.items():
        path = owned.get(tag, GAMES_DIR / f"{tag}.yml")
        payload = content.encode("utf-8")
        if path.is_file() and path.read_bytes() == payload:
            continue
        existed = path.is_file()
        path.write_bytes(payload)
        if existed:
            updated += 1
        else:
            created += 1
    for code in extras:
        path = owned[code]
        if path.resolve().parent != GAMES_DIR.resolve():
            raise RuntimeError(f"拒绝删除元数据目录外的文件: {path}")
        path.unlink()
        deleted += 1

    print(
        f"LinuxGSM metadata refreshed: created={created}, updated={updated}, "
        f"deleted={deleted}, unchanged={len(rendered) - created - updated}, "
        f"managed={len(rendered)}, aliases={len(aliases)}, excluded={len(EXCLUDED_TAGS)}"
    )
    return 0


def parse_args(argv: Iterable[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--check",
        action="store_true",
        help="只校验当前元数据是否与上游最新数据一致，不写文件",
    )
    parser.add_argument(
        "--cache-dir",
        help="可选：缓存上游 serverlist / 游戏页面，重复运行无需重新抓取",
    )
    parser.add_argument(
        "--lgsm-dir",
        help="可选：本地 LinuxGSM checkout，用于离线读取缺失的游戏图标",
    )
    parser.add_argument(
        "--jobs",
        type=int,
        default=4,
        help="抓取官方页面的并发数（默认 4，避免给上游站点造成压力）",
    )
    return parser.parse_args(argv)


if __name__ == "__main__":
    raise SystemExit(refresh(parse_args()))
