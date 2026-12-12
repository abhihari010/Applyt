import { act, render, renderHook, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { authApi, session } from "./api";
import { AuthProvider } from "./AuthContext";
import { useAuth } from "./hooks/useAuth";
import { testUser } from "./test/authValue";

vi.mock("./api", async (importOriginal) => ({
  ...(await importOriginal<typeof import("./api")>()),
  authApi: {
    login: vi.fn(),
    exchangeOAuthCode: vi.fn(),
    logout: vi.fn(),
    getCurrentUser: vi.fn(),
    register: vi.fn(),
    verifyEmail: vi.fn(),
  },
}));

const api = vi.mocked(authApi);
const respond = (data: unknown) => Promise.resolve({ data }) as never;

function Probe() {
  const { user, isLoading } = useAuth();
  return <p>{isLoading ? "loading" : (user?.email ?? "signed out")}</p>;
}

const renderProvider = () =>
  render(
    <AuthProvider>
      <Probe />
    </AuthProvider>,
  );

const useAuthInProvider = () => renderHook(() => useAuth(), { wrapper: AuthProvider });

describe("AuthProvider", () => {
  beforeEach(() => {
    vi.resetAllMocks();
    api.logout.mockReturnValue(respond({}));
  });

  it("is signed out without a session and doesn't call the API", async () => {
    renderProvider();
    expect(await screen.findByText("signed out")).toBeInTheDocument();
    expect(api.getCurrentUser).not.toHaveBeenCalled();
  });

  it("restores an existing session from the server", async () => {
    session.mark();
    api.getCurrentUser.mockReturnValue(respond(testUser));
    renderProvider();
    expect(await screen.findByText(testUser.email)).toBeInTheDocument();
  });

  it("is signed out when the server rejects the session", async () => {
    session.mark();
    api.getCurrentUser.mockRejectedValue(new Error("401"));
    renderProvider();
    expect(await screen.findByText("signed out")).toBeInTheDocument();
  });

  it("removes a token left in localStorage by older versions", async () => {
    localStorage.setItem("app_token", "old");
    renderProvider();
    await screen.findByText("signed out");
    expect(localStorage.getItem("app_token")).toBeNull();
  });

  it("login starts a session and sets the user", async () => {
    api.login.mockReturnValue(respond({ user: testUser }));
    const { result } = useAuthInProvider();
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(() => result.current.login(testUser.email, "secret"));

    expect(api.login).toHaveBeenCalledWith({ email: testUser.email, password: "secret" });
    expect(session.exists()).toBe(true);
    expect(result.current.user).toEqual(testUser);
  });

  it("OAuth login exchanges the one-time code", async () => {
    api.exchangeOAuthCode.mockReturnValue(respond({ user: testUser }));
    const { result } = useAuthInProvider();
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(() => result.current.oauthLogin("code123"));

    expect(api.exchangeOAuthCode).toHaveBeenCalledWith("code123");
    expect(result.current.user).toEqual(testUser);
  });

  it("a failed login starts no session and passes the error on", async () => {
    api.login.mockRejectedValue(new Error("bad credentials"));
    const { result } = useAuthInProvider();
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await expect(result.current.login(testUser.email, "wrong")).rejects.toThrow("bad credentials");

    expect(session.exists()).toBe(false);
    expect(result.current.user).toBeNull();
  });

  it("logout ends the session on the server and clears the user", async () => {
    session.mark();
    api.getCurrentUser.mockReturnValue(respond(testUser));
    const { result } = useAuthInProvider();
    await waitFor(() => expect(result.current.user).toEqual(testUser));

    act(() => result.current.logout());

    expect(api.logout).toHaveBeenCalled();
    expect(session.exists()).toBe(false);
    expect(result.current.user).toBeNull();
  });

  it("registering doesn't sign the user in", async () => {
    api.register.mockReturnValue(respond({ message: "ok" }));
    const { result } = useAuthInProvider();
    await waitFor(() => expect(result.current.isLoading).toBe(false));

    await act(() => result.current.register("Test User", testUser.email, "secret"));

    expect(session.exists()).toBe(false);
    expect(result.current.user).toBeNull();
  });
});

describe("useAuth", () => {
  it("throws outside an AuthProvider", () => {
    const logged = vi.spyOn(console, "error").mockImplementation(() => {});
    expect(() => renderHook(() => useAuth())).toThrow("useAuth must be used within AuthProvider");
    logged.mockRestore();
  });
});
