import { existsSync, statSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import {
  HOST_PLUGIN_ICONS,
  hostPluginIconUrl,
  runtimeJarPluginIconUrl,
  runtimePluginIconCandidates,
  runtimePluginIconUrl,
} from "@/utils/pluginIcons";

const GAME_CODES = [
  "l4d2",
  "dst",
  "dnf_tw",
  "sdtd",
  "stardew",
  "minecraft",
  "freekill",
  "fivem",
  "dn",
];

// vitest 以 frontend 为根运行；兼容从仓库根目录直接调用的场景。
const publicDir = existsSync(
  path.resolve(process.cwd(), "public/icons/plugins")
)
  ? path.resolve(process.cwd(), "public")
  : path.resolve(process.cwd(), "frontend/public");

describe("pluginIcons", () => {
  it("maps all 9 game plugins to host high-resolution icons", () => {
    expect(Object.keys(HOST_PLUGIN_ICONS).sort()).toEqual(
      [...GAME_CODES].sort()
    );
    for (const code of GAME_CODES) {
      expect(hostPluginIconUrl(code)).toBe(`/icons/plugins/${code}.png`);
      expect(runtimePluginIconUrl(code)).toBe(`/icons/plugins/${code}.png`);
      expect(runtimePluginIconCandidates(code)).toEqual([
        `/icons/plugins/${code}.png`,
        `/api/pf4j/plugin/${code}/ui/assets/icon.png`,
      ]);
    }
  });

  it("serves an existing PNG asset for every host icon", () => {
    for (const code of GAME_CODES) {
      const file = path.join(publicDir, "icons", "plugins", `${code}.png`);
      expect(existsSync(file)).toBe(true);
      expect(statSync(file).size).toBeGreaterThan(1000);
    }
  });

  it("falls back to the runtime JAR icon for unknown game codes", () => {
    expect(hostPluginIconUrl("fixture_game")).toBe("");
    expect(runtimePluginIconUrl("fixture_game")).toBe(
      "/api/pf4j/plugin/fixture_game/ui/assets/icon.png"
    );
    expect(runtimePluginIconCandidates("fixture_game")).toEqual([
      "/api/pf4j/plugin/fixture_game/ui/assets/icon.png",
    ]);
  });

  it("returns empty values without a game code", () => {
    expect(hostPluginIconUrl("")).toBe("");
    expect(runtimePluginIconUrl("")).toBe("");
    expect(runtimePluginIconUrl(null)).toBe("");
    expect(runtimePluginIconCandidates("")).toEqual([]);
  });

  it("encodes special characters in game codes", () => {
    expect(runtimeJarPluginIconUrl("a b/c")).toBe(
      "/api/pf4j/plugin/a%20b%2Fc/ui/assets/icon.png"
    );
  });
});
