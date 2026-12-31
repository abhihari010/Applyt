import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { ReactNode } from "react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { expect, it, vi } from "vitest";
import api from "../api";
import ApplicationDetail from "./ApplicationDetail";

vi.mock("../api", () => ({ default: { get: vi.fn() }, applicationsApi: {} }));
vi.mock("../components/AppShell", () => ({
  AppShell: ({ children }: { children: ReactNode }) => <>{children}</>,
  EmptyState: () => null,
  PageLoader: () => null,
}));
vi.mock("../components/tabs/PrepTab", () => ({ default: () => <p>Prep tab</p> }));

const open = (status: string, query = "") => {
  vi.mocked(api.get).mockResolvedValue({
    data: { id: "a1", company: "Globex", role: "Engineer", status, priority: "MEDIUM", createdAt: "2026-12-30T00:00:00Z" },
  });
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter initialEntries={["/applications/a1" + query]}>
        <Routes>
          <Route path="/applications/:id" element={<ApplicationDetail />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
};

it("offers interview prep once the job is at Interview", async () => {
  open("INTERVIEW");
  await userEvent.click(await screen.findByRole("button", { name: "Get ready" }));
  expect(screen.getByText("Prep tab")).toBeInTheDocument();
});

it("doesn't offer it before that", async () => {
  open("APPLIED");
  await screen.findByRole("heading", { name: "Engineer" });
  expect(screen.queryByRole("button", { name: "Get ready" })).not.toBeInTheDocument();
});

it("opens on prep from the board's link", async () => {
  open("INTERVIEW", "?tab=prep");
  expect(await screen.findByText("Prep tab")).toBeInTheDocument();
});
