import router from "@/router";

describe("standalone server lobby route", () => {
  it("is a top-level public route outside MainLayout", () => {
    const top = router.options.routes.find(
      (route) => route.path === "/server-lobby",
    );
    expect(top).toBeTruthy();
    expect(top.meta).toMatchObject({
      title: "服务器大厅",
      requiresAuth: false,
    });
    expect(top.component).toBeTypeOf("function");
    const rootChildren =
      router.options.routes.find((route) => route.path === "/").children || [];
    expect(
      rootChildren.some((route) => route.path?.includes("server-browser")),
    ).toBe(false);
  });

  it("redirects the legacy admin child URL to the standalone URL", () => {
    const legacy = router.options.routes.find(
      (route) => route.path === "/services/server-browser",
    );
    expect(legacy).toBeTruthy();
    expect(legacy.redirect).toBe("/server-lobby");
  });
});
