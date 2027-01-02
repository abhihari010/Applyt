import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, expect, it, vi } from "vitest";
import { contactsApi, notesApi, prepApi, resumeApi } from "../../api";
import PrepTab from "./PrepTab";

vi.mock("../../api", () => ({
  prepApi: { get: vi.fn(), write: vi.fn() },
  resumeApi: { get: vi.fn() },
  billingApi: { get: vi.fn() },
  notesApi: { getByApp: vi.fn() },
  contactsApi: { getByApp: vi.fn() },
}));
vi.mock("../../hooks/useAuth", () => ({ useAuth: () => ({ user: { id: "user-1" } }) }));

const result = {
  questions: [
    { question: "How do you build APIs?", why: "To see depth.", story: ["Built APIs in Java"], tip: "Explain one." },
    { question: "Have you used Kafka?", why: "They need it.", story: [], tip: "Say it's new to you." },
  ],
};
const onOpen = vi.fn();
const saved = (resume: string, jobDescription: string, extra = {}) => {
  vi.mocked(resumeApi.get).mockResolvedValue({ data: { content: resume } } as never);
  vi.mocked(prepApi.get).mockResolvedValue({ data: { jobDescription, result: null, outdated: false, ...extra } } as never);
};
const renderTab = (client = new QueryClient({ defaultOptions: { queries: { retry: false } } })) =>
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <PrepTab applicationId="app-1" company="AT&T" role="C# Developer" onOpen={onOpen} />
      </MemoryRouter>
    </QueryClientProvider>,
  );

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(notesApi.getByApp).mockResolvedValue({ data: [] } as never);
  vi.mocked(contactsApi.getByApp).mockResolvedValue({ data: [] } as never);
});

it("shows this job's notes and contacts next to the questions", async () => {
  saved("My resume", "Java", { result });
  vi.mocked(notesApi.getByApp).mockResolvedValue({ data: [{ id: "n1", content: "They use Kafka" }] } as never);
  vi.mocked(contactsApi.getByApp).mockResolvedValue({ data: [{ id: "c1", name: "Ana Ruiz", email: "ana@x.com" }] } as never);
  renderTab();
  expect(await screen.findByText("They use Kafka")).toBeInTheDocument();
  expect(await screen.findByText("Ana Ruiz")).toBeInTheDocument();
  await userEvent.click(screen.getByRole("button", { name: "Open notes" }));
  expect(onOpen).toHaveBeenCalledWith("notes");
});

it("still shows the questions when notes can't load", async () => {
  saved("My resume", "Java", { result });
  vi.mocked(notesApi.getByApp).mockRejectedValue(new Error("down"));
  renderTab();
  expect(await screen.findByText("1. How do you build APIs?")).toBeInTheDocument();
  expect(await screen.findByText("Couldn't load your notes.")).toBeInTheDocument();
});

it("links to a search for this company and role", async () => {
  saved("", "");
  renderTab();
  const link = await screen.findByRole("link", { name: "See what candidates report on Google" });
  expect(new URL(link.getAttribute("href")!).searchParams.get("q")).toBe("AT&T C# Developer interview questions");
});

it("points to Resume match when the resume or description is missing", async () => {
  saved("My resume", "");
  renderTab();
  expect(await screen.findByRole("button", { name: "Prepare me" })).toBeDisabled();
  await userEvent.click(screen.getByRole("button", { name: "Add them in Resume match" }));
  expect(onOpen).toHaveBeenCalledWith("fit");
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
