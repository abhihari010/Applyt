import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { agentApi, billingApi } from "../api";
import AssistantPanel from "./AssistantPanel";

vi.mock("../api", () => ({
  agentApi: { usage: vi.fn(), chat: vi.fn(), confirm: vi.fn(), reject: vi.fn() },
  billingApi: { get: vi.fn() },
}));
vi.mock("../hooks/useAuth", () => ({ useAuth: () => ({ user: { id: "user-1" } }) }));

const chat = vi.mocked(agentApi.chat);
const usage = vi.mocked(agentApi.usage);
const confirm = vi.mocked(agentApi.confirm);

const action = (id: string) => ({
  id,
  type: "UPDATE_STATUS" as const,
  applicationId: "app-1",
  summary: "Change Northwind Labs (Backend Engineer) from APPLIED to INTERVIEW",
  expiresAt: new Date(Date.now() + 60_000).toISOString(),
});

function renderPanel() {
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <AssistantPanel />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

async function askForChange(id: string) {
  chat.mockResolvedValue({
    data: { response: "I proposed moving it to **INTERVIEW**.", pendingActions: [action(id)] },
  } as never);
  renderPanel();
  await userEvent.click(screen.getByRole("button", { name: "Ask Applyt" }));
  await userEvent.type(screen.getByLabelText("Message the assistant"), "I got an interview at Northwind{Enter}");
  await screen.findByText(/from APPLIED to INTERVIEW/);
}

describe("AssistantPanel", () => {
  beforeEach(() => {
    sessionStorage.clear();
    vi.clearAllMocks();
    usage.mockResolvedValue({ data: { used: 0, limit: 30 } } as never);
    vi.mocked(billingApi.get).mockResolvedValue({ data: { canUpgrade: false } } as never);
  });

  it("shows how many messages are used and updates it after each one", async () => {
    usage.mockResolvedValueOnce({ data: { used: 11, limit: 30 } } as never);
    usage.mockResolvedValueOnce({ data: { used: 12, limit: 30 } } as never);
    chat.mockRejectedValueOnce({ response: { status: 500 } });
    renderPanel();
    expect(usage).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole("button", { name: "Ask Applyt" }));
    expect(await screen.findByText("11 of 30 messages this month")).toBeInTheDocument();

    await userEvent.type(screen.getByLabelText("Message the assistant"), "Hi{Enter}");

    expect(await screen.findByText("12 of 30 messages this month")).toBeInTheDocument();
  });

  it("shows a proposed change and applies it only when confirmed", async () => {
    confirm.mockResolvedValue({} as never);
    await askForChange("action-1");

    expect(chat).toHaveBeenCalledWith("I got an interview at Northwind", expect.any(String));
    expect(screen.getByText("INTERVIEW").tagName).toBe("STRONG");
    expect(confirm).not.toHaveBeenCalled();

    await userEvent.click(screen.getByRole("button", { name: "Confirm" }));

    expect(confirm).toHaveBeenCalledWith("action-1");
    expect(await screen.findByText("Done")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Confirm" })).not.toBeInTheDocument();
  });

  it("says so when the server no longer has the action", async () => {
    confirm.mockRejectedValue({ response: { status: 404 } });
    await askForChange("action-2");

    await userEvent.click(screen.getByRole("button", { name: "Confirm" }));

    expect(await screen.findByText(/already handled or has expired/)).toBeInTheDocument();
  });

  it("doesn't claim to know the result when the page reloads during a confirm", async () => {
    confirm.mockReturnValueOnce(new Promise(() => {}) as never);
    await askForChange("action-3");
    await userEvent.click(screen.getByRole("button", { name: "Confirm" }));
    cleanup();
    renderPanel();

    expect(screen.getByRole("alert")).toHaveTextContent("couldn't tell if that went through");

    // The first try did reach the server, so it no longer has the action.
    confirm.mockRejectedValueOnce({ response: { status: 404 } });
    await userEvent.click(screen.getByRole("button", { name: "Confirm" }));

    expect(await screen.findByText(/Check the application before asking again/)).toBeInTheDocument();
  });

  it("shows the monthly limit without a retry", async () => {
    const error = "You've used all 30 of your assistant messages for this month. You can send more from January 1.";
    chat.mockRejectedValueOnce({ response: { status: 429, data: { error, code: "MONTHLY_LIMIT" } } });
    renderPanel();
    await userEvent.click(screen.getByRole("button", { name: "Ask Applyt" }));
    await userEvent.type(screen.getByLabelText("Message the assistant"), "Hi{Enter}");

    expect(await screen.findByRole("alert")).toHaveTextContent(error);
    expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
  });

  it.each([true, false])("offers an upgrade at the monthly limit only to those who can (%s)", async (canUpgrade) => {
    vi.mocked(billingApi.get).mockResolvedValue({ data: { canUpgrade } } as never);
    chat.mockRejectedValueOnce({ response: { status: 429, data: { error: "None left.", code: "MONTHLY_LIMIT" } } });
    renderPanel();
    await userEvent.click(screen.getByRole("button", { name: "Ask Applyt" }));
    await userEvent.type(screen.getByLabelText("Message the assistant"), "Hi{Enter}");
    await screen.findByText("None left.");

    if (canUpgrade) {
      expect(await screen.findByRole("link", { name: "Upgrade to Pro" })).toHaveAttribute("href", "/settings?tab=plan");
    } else {
      await waitFor(() => expect(billingApi.get).toHaveBeenCalled());
      expect(screen.queryByRole("link", { name: "Upgrade to Pro" })).not.toBeInTheDocument();
    }
  });

  it("offers a retry when the chat request fails", async () => {
    chat.mockRejectedValueOnce({ response: { status: 500 } });
    renderPanel();
    await userEvent.click(screen.getByRole("button", { name: "Ask Applyt" }));
    await userEvent.type(screen.getByLabelText("Message the assistant"), "Hi{Enter}");

    expect(await screen.findByRole("alert")).toHaveTextContent("couldn't answer");

    chat.mockResolvedValueOnce({ data: { response: "Hello!", pendingActions: [] } } as never);
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByText("Hello!")).toBeInTheDocument();
    expect(chat).toHaveBeenLastCalledWith("Hi", expect.any(String));

    // The same conversation until the user starts a new one.
    const idOfLastMessage = () => chat.mock.lastCall![1];
    const firstId = idOfLastMessage();
    chat.mockResolvedValue({ data: { response: "Sure", pendingActions: [] } } as never);
    await userEvent.type(screen.getByLabelText("Message the assistant"), "And now?{Enter}");
    await screen.findByText("Sure");
    expect(idOfLastMessage()).toBe(firstId);

    await userEvent.click(screen.getByRole("button", { name: "Start a new conversation" }));
    await userEvent.type(screen.getByLabelText("Message the assistant"), "Fresh start{Enter}");
    expect(idOfLastMessage()).not.toBe(firstId);
  });
});
