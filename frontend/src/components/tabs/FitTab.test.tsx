import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, expect, it, vi } from "vitest";
import { billingApi, fitApi, resumeApi } from "../../api";
import FitTab from "./FitTab";

vi.mock("../../api", () => ({
  fitApi: { get: vi.fn(), check: vi.fn(), saveJobDescription: vi.fn() },
  resumeApi: { get: vi.fn(), save: vi.fn(), delete: vi.fn() },
  billingApi: { get: vi.fn() },
}));
vi.mock("../../hooks/useAuth", () => ({ useAuth: () => ({ user: { id: "user-1" } }) }));

const result = {
  summary: "A good fit.",
  matches: [{ requirement: "Java", reason: "You built APIs in Java.", evidence: ["Built APIs in Java", "Taught Java"] }],
  unconfirmed: [{ requirement: "Kubernetes", reason: "This shows Docker, not Kubernetes." }],
  gaps: ["Kafka"],
  optionalGaps: ["Go"],
  rewrites: [{ original: "Led a team", suggestion: "Led 3 engineers", reason: "Clearer." }],
};

const saved = (resume: string, jobDescription: string, extra = {}) => {
  vi.mocked(resumeApi.get).mockResolvedValue({ data: { content: resume } } as never);
  vi.mocked(fitApi.get).mockResolvedValue({
    data: { jobDescription, result: null, outdated: false, ...extra },
  } as never);
};

const renderTab = (client = new QueryClient({ defaultOptions: { queries: { retry: false } } })) =>
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <FitTab applicationId="app-1" />
      </MemoryRouter>
    </QueryClientProvider>,
  );

beforeEach(() => vi.clearAllMocks());

it("asks for a resume before checking, and keeps it once saved", async () => {
  saved("", "Java needed");
  vi.mocked(resumeApi.save).mockImplementation(async () => {
    saved("My resume", "Java needed");
    return {} as never;
  });
  renderTab();

  const resume = await screen.findByLabelText("Your resume", { selector: "textarea" });
  expect(screen.getByRole("button", { name: "Check my fit" })).toBeDisabled();
  await userEvent.type(resume, "My resume");
  await userEvent.click(screen.getByRole("button", { name: "Save" }));

  expect(await screen.findByText("My resume", { selector: "p" })).toBeInTheDocument();
  expect(resumeApi.save).toHaveBeenCalledWith("My resume");
  expect(screen.getByRole("button", { name: "Check my fit" })).toBeEnabled();
});

it("shows the match", async () => {
  saved("My resume", "Java needed");
  vi.mocked(fitApi.check).mockResolvedValue({
    data: { jobDescription: "Java needed", result, outdated: false },
  } as never);
  renderTab();

  await userEvent.click(await screen.findByRole("button", { name: "Check my fit" }));

  expect(await screen.findByText("You built APIs in Java.")).toBeInTheDocument();
  expect(screen.getByText("Built APIs in Java")).not.toBeVisible();
  await userEvent.click(screen.getByText("Show 2 lines from your resume"));
  expect(screen.getByText("Built APIs in Java")).toBeVisible();
  expect(screen.getByText("Kafka")).toBeInTheDocument();
  expect(screen.getByRole("heading", { name: "Couldn't confirm" })).toBeInTheDocument();
  expect(screen.getByText("Taught Java")).toBeInTheDocument();
  expect(screen.getByText("This shows Docker, not Kubernetes.")).toBeInTheDocument();
  expect(screen.getByText("Go")).toBeInTheDocument();
  expect(screen.getByText("Try: Led 3 engineers")).toBeInTheDocument();
  expect(screen.queryByText(/resume has changed/)).not.toBeInTheDocument();
});

it("can show the whole resume", async () => {
  saved("One\nTwo\nThree\nFour\nFive", "Short");
  renderTab();

  await userEvent.click(await screen.findByRole("button", { name: "Show all: Your resume" }));

  expect(screen.getByText(/Five/)).not.toHaveClass("line-clamp-4");
  expect(screen.queryByRole("button", { name: "Show all: Job description" })).not.toBeInTheDocument();
});

it("says when the resume changed after the check", async () => {
  saved("My resume", "Java needed", { result, outdated: true });
  renderTab();
  expect(await screen.findByText(/resume has changed/)).toBeInTheDocument();
});

it("says why a check could not be saved", async () => {
  saved("My resume", "Java needed");
  vi.mocked(fitApi.check).mockRejectedValue({
    response: { status: 400, data: { message: "The job description changed." } },
  });
  renderTab();
  await userEvent.click(await screen.findByRole("button", { name: "Check my fit" }));
  expect(await screen.findByRole("alert")).toHaveTextContent("The job description changed.");
});

it("offers an upgrade at the monthly limit", async () => {
  saved("My resume", "Java needed");
  vi.mocked(billingApi.get).mockResolvedValue({ data: { canUpgrade: true } } as never);
  vi.mocked(fitApi.check).mockRejectedValue({
    response: { status: 429, data: { error: "None left.", code: "MONTHLY_LIMIT" } },
  });
  renderTab();

  await userEvent.click(await screen.findByRole("button", { name: "Check my fit" }));

  expect(await screen.findByRole("alert")).toHaveTextContent("None left.");
  expect(await screen.findByRole("link", { name: "Upgrade to Pro" })).toHaveAttribute("href", "/settings?tab=plan");
});

it("asks before deleting the resume, and says if that failed", async () => {
  saved("My resume", "Java needed");
  vi.mocked(resumeApi.delete).mockRejectedValue(new Error("offline"));
  renderTab();
  await userEvent.click(await screen.findByRole("button", { name: "Edit: Your resume" }));
  await userEvent.click(screen.getByRole("button", { name: "Delete" }));

  expect(screen.getByText(/interview prep of all your applications/)).toBeInTheDocument();
  expect(resumeApi.delete).not.toHaveBeenCalled();
  await userEvent.click(screen.getAllByRole("button", { name: "Delete" })[1]);

  expect(await screen.findByRole("alert")).toHaveTextContent("Couldn't delete that.");
  expect(resumeApi.delete).toHaveBeenCalledTimes(1);
});

it("says why a description could not be saved", async () => {
  saved("My resume", "");
  vi.mocked(fitApi.saveJobDescription).mockRejectedValue({
    response: { status: 400, data: { message: "Your fit is still being checked." } },
  });
  renderTab();
  await userEvent.type(await screen.findByLabelText("Job description", { selector: "textarea" }), "Java");
  await userEvent.click(screen.getByRole("button", { name: "Save" }));
  expect(await screen.findByRole("alert")).toHaveTextContent("Couldn't save that. Your fit is still being checked.");
});

it("keeps all of a paste that is too long, and won't save it", async () => {
  saved("", "Java needed");
  renderTab();
  const resume = await screen.findByLabelText("Your resume", { selector: "textarea" });
  fireEvent.change(resume, { target: { value: "x".repeat(20005) } });

  expect(resume).toHaveValue("x".repeat(20005));
  expect(screen.getByText(/Remove 5 to save it/)).toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Save" })).toBeDisabled();
});

it("can't save or delete while a check runs, because that would waste it", async () => {
  saved("My resume", "Java needed");
  let finish = (_: unknown) => {};
  vi.mocked(fitApi.check).mockReturnValue(new Promise((resolve) => (finish = resolve)) as never);
  renderTab();
  await userEvent.click(await screen.findByRole("button", { name: "Check my fit" }));
  await userEvent.click(screen.getByRole("button", { name: "Edit: Your resume" }));
  await userEvent.click(screen.getByRole("button", { name: "Edit: Job description" }));

  const buttons = () => [...screen.getAllByRole("button", { name: "Save" }), screen.getByRole("button", { name: "Delete" })];
  expect(buttons()).toHaveLength(3);
  buttons().forEach((button) => expect(button).toBeDisabled());
  finish({ data: { jobDescription: "Java needed", result, outdated: false } });
  await waitFor(() => buttons().forEach((button) => expect(button).toBeEnabled()));
});

it("still shows a running check after leaving and coming back", async () => {
  saved("My resume", "Java needed");
  let finish = (_: unknown) => {};
  vi.mocked(fitApi.check).mockReturnValue(new Promise((resolve) => (finish = resolve)) as never);
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const first = renderTab(client);
  await userEvent.click(await screen.findByRole("button", { name: "Check my fit" }));
  first.unmount();
  renderTab(client);

  expect(await screen.findByRole("button", { name: "Checking…" })).toBeDisabled();
  finish({ data: { jobDescription: "Java needed", result, outdated: false } });
  await waitFor(() => expect(screen.getByRole("button", { name: "Check again" })).toBeEnabled());
  expect(screen.getByText("A good fit.")).toBeInTheDocument();
});
