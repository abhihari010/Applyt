import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { expect, it, vi } from "vitest";
import api from "../api";
import Board from "./Board";

vi.mock("../api", () => ({ default: { get: vi.fn(), patch: vi.fn() } }));
vi.mock("../hooks/useAuth", () => ({ useAuth: () => ({ user: { id: "user-1" } }) }));
vi.mock("../components/Nav", () => ({ default: () => null }));

const app = (id: string, company: string, status: string, dateApplied: string, priority = "MEDIUM") => ({
  id, company, role: "Engineer", status, dateApplied, priority,
});

const renderBoard = () => {
  vi.mocked(api.get).mockResolvedValue({
    data: [
      app("1", "Older", "APPLIED", "2026-08-02"),
      app("2", "Newer", "APPLIED", "2026-11-09", "HIGH"),
      app("3", "Turned down", "REJECTED", "2026-08-05"),
    ],
  } as never);
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter>
        <Board />
      </MemoryRouter>
    </QueryClientProvider>,
  );
};

it("shows the newest first, and a priority only when it isn't medium", async () => {
  renderBoard();
  const cards = within(await screen.findByRole("region", { name: "Applied" })).getAllByRole("button", { name: /Engineer/ });
  expect(cards[0]).toHaveTextContent(/Newer.*high/i);
  expect(cards[1]).toHaveTextContent("Older");
  expect(cards[1]).not.toHaveTextContent(/medium/i);
});

it("keeps rejected and empty stages narrow until opened", async () => {
  renderBoard();
  await userEvent.click(await screen.findByRole("button", { name: "Show Rejected, 1" }));
  expect(screen.getByText("Turned down")).toBeInTheDocument();
  await userEvent.click(screen.getByRole("button", { name: "Hide Rejected" }));
  expect(screen.queryByText("Turned down")).not.toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Show Saved, 0" })).toBeInTheDocument();
});

it("opens rejected when a search finds something there", async () => {
  renderBoard();
  await userEvent.type(await screen.findByLabelText("Search applications"), "turned");
  expect(screen.getByText("Turned down")).toBeInTheDocument();
});
