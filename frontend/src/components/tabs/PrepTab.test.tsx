import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, expect, it, vi } from "vitest";
import { prepApi, resumeApi } from "../../api";
import PrepTab from "./PrepTab";

vi.mock("../../api", () => ({
  prepApi: { get: vi.fn(), write: vi.fn() },
  resumeApi: { get: vi.fn() },
  billingApi: { get: vi.fn() },
}));
vi.mock("../../hooks/useAuth", () => ({ useAuth: () => ({ user: { id: "user-1" } }) }));

const result = {
  questions: [
    { question: "How do you build APIs?", why: "To see depth.", story: ["Built APIs in Java"], tip: "Explain one." },
    { question: "Have you used Kafka?", why: "They need it.", story: [], tip: "Say it's new to you." },
  ],
};
const onOpenFit = vi.fn();
const saved = (resume: string, jobDescription: string, extra = {}) => {
  vi.mocked(resumeApi.get).mockResolvedValue({ data: { content: resume } } as never);
  vi.mocked(prepApi.get).mockResolvedValue({ data: { jobDescription, result: null, outdated: false, ...extra } } as never);
};
const renderTab = (client = new QueryClient({ defaultOptions: { queries: { retry: false } } })) =>
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <PrepTab applicationId="app-1" onOpenFit={onOpenFit} />
      </MemoryRouter>
    </QueryClientProvider>,
  );

beforeEach(() => vi.clearAllMocks());

it("points to Resume match when the resume or description is missing", async () => {
  saved("My resume", "");
  renderTab();
  expect(await screen.findByRole("button", { name: "Prepare me" })).toBeDisabled();
  await userEvent.click(screen.getByRole("button", { name: "Add them in Resume match" }));
  expect(onOpenFit).toHaveBeenCalled();
});

it("shows the questions, and says when the resume has no story", async () => {
  saved("My resume", "Java and Kafka");
  vi.mocked(prepApi.write).mockResolvedValue({ data: { jobDescription: "Java and Kafka", result, outdated: false } } as never);
  renderTab();
  await userEvent.click(await screen.findByRole("button", { name: "Prepare me" }));

  expect(await screen.findByText("1. How do you build APIs?")).toBeInTheDocument();
  expect(screen.getByText("Built APIs in Java")).toBeInTheDocument();
  expect(screen.getAllByText(/didn't find a story/)).toHaveLength(1);
  expect(screen.getByText("Say it's new to you.", { exact: false })).toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Write new questions" })).toBeEnabled();
});

it("says when the resume changed after they were written", async () => {
  saved("My resume", "Java", { result, outdated: true });
  renderTab();
  expect(await screen.findByText(/resume has changed/)).toBeInTheDocument();
});

it("waits while a resume match runs for the same application", async () => {
  saved("My resume", "Java");
  const client = new QueryClient();
  client.getMutationCache()
    .build(client, { mutationKey: ["geminiCheck", "app-1", "fit"], mutationFn: () => new Promise(() => {}) })
    .execute(undefined);
  renderTab(client);
  expect(await screen.findByRole("button", { name: "Prepare me" })).toBeDisabled();
  expect(screen.getByRole("status")).toHaveTextContent("still working");
});
