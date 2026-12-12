import { AxiosError, type InternalAxiosRequestConfig } from "axios";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import api, { session } from "./api";

let calls: InternalAxiosRequestConfig[] = [];

/** Fake server: `statusFor(url, callNumberForThatUrl)` picks each response's status. */
function server(statusFor: (url: string, nth: number) => number) {
  api.defaults.adapter = async (config) => {
    calls.push(config);
    const status = statusFor(config.url!, calls.filter((c) => c.url === config.url).length);
    if (status >= 400) {
      throw new AxiosError("failed", "ERR", config, null, {
        status,
        statusText: "",
        data: {},
        headers: {},
        config,
      });
    }
    return { status, statusText: "OK", data: {}, headers: {}, config };
  };
}

const urls = () => calls.map((c) => c.url);

const onPage = (pathname: string) => {
  const location = { pathname, href: pathname };
  vi.stubGlobal("location", location);
  return location;
};

describe("api client", () => {
  beforeEach(() => {
    calls = [];
    session.mark();
  });
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("sends cookies and the CSRF header instead of a Bearer token", async () => {
    server(() => 200);
    await api.get("/apps");
    expect(calls[0].withCredentials).toBe(true);
    expect(calls[0].headers["X-Requested-With"]).toBe("XMLHttpRequest");
    expect(calls[0].headers.Authorization).toBeUndefined();
  });

  it("refreshes an expired session once and retries the request", async () => {
    server((url, nth) => (url === "/apps" && nth === 1 ? 401 : 200));
    await api.get("/apps");
    expect(urls()).toEqual(["/apps", "/auth/refresh", "/apps"]);
    expect(session.exists()).toBe(true);
  });

  it("requests failing together share one refresh", async () => {
    server((url, nth) => (url !== "/auth/refresh" && nth === 1 ? 401 : 200));
    await Promise.all([api.get("/apps"), api.get("/reminders")]);
    expect(urls().filter((u) => u === "/auth/refresh")).toHaveLength(1);
  });

  it("ends the session and goes to login when refreshing fails", async () => {
    const location = onPage("/dashboard");
    server(() => 401);

    await expect(api.get("/apps")).rejects.toThrow();

    expect(session.exists()).toBe(false);
    expect(location.href).toBe("/login");
  });

  it.each(["/login", "/signup"])("doesn't redirect a failed sign-in on %s", async (path) => {
    const location = onPage(path);
    server(() => 401);

    await expect(api.post("/auth/login")).rejects.toThrow();

    expect(urls()).toEqual(["/auth/login"]);
    expect(location.href).toBe(path);
  });

  it("keeps the session on other errors", async () => {
    const location = onPage("/dashboard");
    server(() => 500);

    await expect(api.get("/apps")).rejects.toThrow();

    expect(urls()).toEqual(["/apps"]);
    expect(session.exists()).toBe(true);
    expect(location.href).toBe("/dashboard");
  });
});
