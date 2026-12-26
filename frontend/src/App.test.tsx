import { ReactNode } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { Link } from "react-router-dom";
import { expect, it, vi } from "vitest";
import { agentApi } from "./api";
import App from "./App";

vi.mock("./api", () => ({ agentApi: { usage: vi.fn(() => Promise.resolve({ data: { used: 0, limit: 30 } })), chat: vi.fn(), confirm: vi.fn(), reject: vi.fn() } }));
vi.mock("./AuthContext", () => ({ AuthProvider: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock("./hooks/useAuth", () => ({ useAuth: () => ({ user: { id: "user-1" }, isLoading: false }) }));
vi.mock("./pages/Dashboard", () => ({ default: () => <Link to="/board">Go to board</Link> }));
vi.mock("./pages/Board", () => ({ default: () => <h1>Board page</h1> }));

it("still shows the assistant's reply when the user changes page while waiting", async () => {
  let reply: (value: unknown) => void = () => {};
  vi.mocked(agentApi.chat).mockReturnValue(new Promise((resolve) => (reply = resolve)) as never);
  window.history.pushState({}, "", "/dashboard");
  render(
    <QueryClientProvider client={new QueryClient()}>
      <App />
    </QueryClientProvider>,
  );

  await userEvent.click(await screen.findByRole("button", { name: "Ask Applyt" }));
  await userEvent.type(screen.getByLabelText("Message the assistant"), "Hi{Enter}");
  await userEvent.click(await screen.findByText("Go to board"));
  await screen.findByText("Board page");
  await act(async () => reply({ data: { response: "Hello!", pendingActions: [] } }));

  expect(await screen.findByText("Hello!")).toBeInTheDocument();
});
