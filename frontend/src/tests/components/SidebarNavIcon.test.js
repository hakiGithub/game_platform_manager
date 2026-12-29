import { describe, expect, it } from "vitest";
import { mount } from "@vue/test-utils";
import SidebarNavIcon from "@/components/SidebarNavIcon.vue";

const NAV_ICON_NAMES = [
  "overview",
  "hosts",
  "containers",
  "instances",
  "games",
  "tasks",
  "store",
  "settings",
];

describe("SidebarNavIcon", () => {
  it.each(NAV_ICON_NAMES)(
    "renders the %s glyph as a 24-grid currentColor svg",
    (name) => {
      const wrapper = mount(SidebarNavIcon, { props: { name } });
      const svg = wrapper.find("svg.sidebar-nav-icon");

      expect(svg.exists()).toBe(true);
      expect(svg.attributes("data-icon")).toBe(name);
      expect(svg.attributes("viewBox")).toBe("0 0 24 24");
      expect(svg.attributes("fill")).toBe("none");
      expect(svg.attributes("stroke")).toBe("currentColor");
      expect(svg.attributes("aria-hidden")).toBe("true");
      expect(svg.findAll("path, rect, circle").length).toBeGreaterThan(0);
    }
  );

  it("gives every host menu entry its own distinct geometry", () => {
    const markup = NAV_ICON_NAMES.map((name) =>
      mount(SidebarNavIcon, { props: { name } }).html()
    );
    expect(new Set(markup).size).toBe(NAV_ICON_NAMES.length);
  });

  it("pairs the stroke with a subtle duotone fill for every glyph", () => {
    for (const name of NAV_ICON_NAMES) {
      const wrapper = mount(SidebarNavIcon, { props: { name } });
      const duotoneFills = wrapper.findAll("[fill-opacity]");
      expect(duotoneFills.length).toBeGreaterThan(0);
      for (const fill of duotoneFills) {
        expect(fill.attributes("fill")).toBe("currentColor");
        expect(Number(fill.attributes("fill-opacity"))).toBeLessThanOrEqual(0.2);
      }
    }
  });

  it("falls back to a neutral glyph for an unknown name", () => {
    const wrapper = mount(SidebarNavIcon, { props: { name: "unknown-entry" } });
    const svg = wrapper.find("svg.sidebar-nav-icon");

    expect(svg.exists()).toBe(true);
    expect(svg.attributes("data-icon")).toBe("unknown-entry");
    expect(svg.findAll("circle").length).toBe(2);
  });
});
