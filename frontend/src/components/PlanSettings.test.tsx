import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, fireEvent, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { billingApi } from "../api";
import PlanSettings from "./PlanSettings";

vi.mock("../api", () => ({ billingApi: { get: vi.fn(), checkout: vi.fn(), portal: vi.fn() } }));
vi.mock("../hooks/useAuth", () => ({ useAuth: () => ({ user: { id: "user-1" } }) }));

const free = { plan: "FREE", freeLimit: 30, proLimit: 300, canUpgrade: true, canManage: false };
const pro = { ...free, plan: "PRO", canUpgrade: false, canManage: true };
const get = vi.mocked(billingApi.get);
const assign = vi.fn();

const renderPlan = (url = "/settings?tab=plan") =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter initialEntries={[url]}>
        <PlanSettings />
      </MemoryRouter>
    </QueryClientProvider>,
  );

beforeEach(() => {
  vi.clearAllMocks();
  vi.stubGlobal("location", { assign });
});
afterEach(() => vi.unstubAllGlobals());

it("sends a free user to Stripe to pay", async () => {
  get.mockResolvedValue({ data: free } as never);
  vi.mocked(billingApi.checkout).mockResolvedValue({ data: { url: "https://checkout.test" } } as never);
  renderPlan();

  expect(await screen.findByRole("link", { name: "terms and refund rules" })).toHaveAttribute(
    "href",
    "/terms-of-service",
  );
  await userEvent.click(await screen.findByRole("button", { name: "Upgrade to Pro" }));

  expect(assign).toHaveBeenCalledWith("https://checkout.test");
  expect(screen.queryByRole("button", { name: "Manage billing" })).not.toBeInTheDocument();
});

it("lets a failed upgrade be tried again", async () => {
  get.mockResolvedValue({ data: free } as never);
  vi.mocked(billingApi.checkout).mockRejectedValue(new Error());
  renderPlan();

  await userEvent.click(await screen.findByRole("button", { name: "Upgrade to Pro" }));

  expect(await screen.findByRole("alert")).toHaveTextContent("Couldn't open the billing page");
  expect(screen.getByRole("button", { name: "Upgrade to Pro" })).toBeEnabled();
});

it("can be used again after coming back from Stripe with the Back button", async () => {
  get.mockResolvedValue({ data: free } as never);
  vi.mocked(billingApi.checkout).mockResolvedValue({ data: { url: "https://checkout.test" } } as never);
  renderPlan();
  const upgrade = await screen.findByRole("button", { name: "Upgrade to Pro" });
  await userEvent.click(upgrade);
  expect(upgrade).toBeDisabled();

  fireEvent(window, new Event("pageshow"));

  expect(upgrade).toBeEnabled();
});

it("sends a Pro user to manage their subscription", async () => {
  get.mockResolvedValue({ data: pro } as never);
  vi.mocked(billingApi.portal).mockResolvedValue({ data: { url: "https://portal.test" } } as never);
  renderPlan();

  await userEvent.click(await screen.findByRole("button", { name: "Manage billing" }));

  expect(assign).toHaveBeenCalledWith("https://portal.test");
});

it("waits for the payment to arrive after checkout, without offering to pay again", async () => {
  get.mockResolvedValueOnce({ data: free } as never).mockResolvedValue({ data: pro } as never);
  renderPlan("/settings?tab=plan&checkout=success");

  expect(await screen.findByText("Confirming your payment")).toBeInTheDocument();
  expect(screen.queryByText(/Free plan|before you pay/)).not.toBeInTheDocument();
  expect(screen.queryByRole("button", { name: "Upgrade to Pro" })).not.toBeInTheDocument();
  expect(await screen.findByText(/You're on Pro/, {}, { timeout: 4000 })).toBeInTheDocument();
});

it("stops checking and says so when the payment takes over a minute to arrive", async () => {
  vi.useFakeTimers();
  try {
    get.mockResolvedValue({ data: free } as never);
    renderPlan("/settings?tab=plan&checkout=success");
    await act(() => vi.advanceTimersByTimeAsync(61_000));

    expect(screen.getByRole("status")).toHaveTextContent("taking longer than usual");
    expect(screen.queryByRole("button", { name: "Upgrade to Pro" })).not.toBeInTheDocument();
    const calls = get.mock.calls.length;
    expect(calls).toBeGreaterThan(20);
    await act(() => vi.advanceTimersByTimeAsync(10_000));
    expect(get).toHaveBeenCalledTimes(calls);
  } finally {
    vi.useRealTimers();
  }
});

it("opens checkout once for someone who chose Pro before logging in", async () => {
  get.mockResolvedValue({ data: free } as never);
  vi.mocked(billingApi.checkout).mockResolvedValue({ data: { url: "https://checkout.test" } } as never);
  renderPlan("/settings?tab=plan&checkout=start");

  await waitFor(() => expect(assign).toHaveBeenCalledWith("https://checkout.test"));
  expect(billingApi.checkout).toHaveBeenCalledTimes(1);
});

it("doesn't open checkout for someone already on Pro", async () => {
  get.mockResolvedValue({ data: pro } as never);
  renderPlan("/settings?tab=plan&checkout=start");

  expect(await screen.findByText("Pro plan")).toBeInTheDocument();
  expect(billingApi.checkout).not.toHaveBeenCalled();
});
