import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { jobsApi } from "../api";
import OpenJobs from "./OpenJobs";

vi.mock("../api", () => ({ jobsApi: { getOpenJobs: vi.fn() } }));
vi.mock("../components/AppShell", async (original) => ({
  ...(await original<typeof import("../components/AppShell")>()),
  AppShell: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));

const job = {
  type: "NEW_GRAD",
  company: "Acme",
  role: "Engineer",
  location: "Allen, TX; Springfield, MO",
  datePosted: "2026-12-29T19:07:32Z",
  jobUrl: "https://acme.test",
};

const renderPage = () =>
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter>
        <OpenJobs />
      </MemoryRouter>
    </QueryClientProvider>,
  );

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(jobsApi.getOpenJobs).mockResolvedValue({
    data: { content: [job], totalElements: 45, totalPages: 3 },
  } as never);
});

afterEach(() => vi.useRealTimers());

it("stays on the next page when it's clicked right away", async () => {
  vi.useFakeTimers();
  renderPage();
  await act(() => vi.advanceTimersByTimeAsync(50));
  fireEvent.click(screen.getByText("Next"));
  await act(() => vi.advanceTimersByTimeAsync(1000)); // Past the search delay
  expect(screen.getByText("Page 2 of 3")).toBeInTheDocument();
});

it("filters and searches from the first page", async () => {
  renderPage();
  expect(await screen.findByText(/Acme · New grad/)).toBeInTheDocument();
  await userEvent.click(screen.getByRole("button", { name: "Next" }));
  await screen.findByText("Page 2 of 3");

  await userEvent.click(screen.getByRole("button", { name: "New grad" }));
  expect(screen.getByRole("button", { name: "New grad" })).toHaveAttribute("aria-pressed", "true");
  await waitFor(() =>
    expect(jobsApi.getOpenJobs).toHaveBeenLastCalledWith({ page: 0, size: 20, type: "NEW_GRAD", search: undefined }),
  );

  await userEvent.type(screen.getByRole("searchbox"), "austin");
  await waitFor(() =>
    expect(jobsApi.getOpenJobs).toHaveBeenLastCalledWith({ page: 0, size: 20, type: "NEW_GRAD", search: "austin" }),
  );
  // Not one request per letter.
  expect(jobsApi.getOpenJobs).toHaveBeenCalledTimes(4);
});

it("says when nothing matches", async () => {
  vi.mocked(jobsApi.getOpenJobs).mockResolvedValue({
    data: { content: [], totalElements: 0, totalPages: 0 },
  } as never);
  renderPage();
  await userEvent.type(screen.getByRole("searchbox"), "zzz");
  expect(await screen.findByText("No jobs match")).toBeInTheDocument();
});

it("shows an error, not an empty list, when jobs can't load", async () => {
  vi.mocked(jobsApi.getOpenJobs).mockRejectedValue(new Error("down"));
  renderPage();
  expect(await screen.findByRole("alert")).toHaveTextContent("We couldn't load open jobs");
  expect(screen.queryByText("No open jobs available")).not.toBeInTheDocument();
});
