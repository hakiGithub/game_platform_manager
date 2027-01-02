import { describe, expect, it } from "vitest";
import {
  connectionTypeLabel,
  fallbackDescription,
  formatPlayerCount,
  iconCandidates,
  isSafeLaunchUrl,
} from "@/utils/serverConnect";

describe("serverConnect helpers", () => {
  it("accepts safe custom protocols and rejects script/web navigation URLs", () => {
    expect(isSafeLaunchUrl("steam://connect/203.0.113.5:27015")).toBe(true);
    expect(isSafeLaunchUrl("fivem://connect/example.com:30120")).toBe(true);
    expect(isSafeLaunchUrl("javascript:alert(1)")).toBe(false);
    expect(isSafeLaunchUrl("https://example.com")).toBe(false);
    expect(isSafeLaunchUrl("steam://connect/host name:27015")).toBe(false);
    expect(isSafeLaunchUrl("")).toBe(false);
  });

  it("orders and deduplicates icon fallbacks", () => {
    const icons = iconCandidates({
      gameCode: "l4d2",
      iconUrl: "/icons/l4d2.jpg",
    });
    expect(icons[0]).toBe("/icons/plugins/l4d2.png");
    expect(icons).toContain("/icons/l4d2.jpg");
    expect(new Set(icons).size).toBe(icons.length);
    expect(iconCandidates({ iconUrl: "/icons/custom.png" })).toEqual([
      "/icons/custom.png",
    ]);
  });

  it("formats player counts and labels without inventing values", () => {
    expect(
      formatPlayerCount({
        status: "running",
        onlinePlayers: 3,
        maxPlayers: 16,
      }),
    ).toBe("3 / 16");
    expect(formatPlayerCount({ status: "running", onlinePlayers: 3 })).toBe(
      "3",
    );
    expect(formatPlayerCount({ status: "stopped", onlinePlayers: 0 })).toBe(
      "—",
    );
    expect(connectionTypeLabel("steam")).toBe("Steam");
    expect(connectionTypeLabel("protocol")).toBe("客户端协议");
    expect(connectionTypeLabel("copy")).toBe("地址连接");
    expect(
      fallbackDescription({ gameName: "Minecraft", hostName: "Node-1" }),
    ).toContain("Minecraft");
  });
});
