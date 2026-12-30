import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";
import apiClient from "../api";
import { applicationDraft } from "../applicationDraft";
import NewApplication from "./NewApplication";

vi.mock("../api", () => ({ default: { post: vi.fn() } }));
let userId = "user-1";
vi.mock("../hooks/useAuth", () => ({ useAuth: () => ({ user: { id: userId } }) }));
vi.mock("../components/AppShell", () => ({
  AppShell: ({ children }: { children: ReactNode }) => <>{children}</>,
  PageHeader: ({ actions }: { actions: ReactNode }) => <>{actions}</>,
}));

const post = vi.mocked(apiClient.post);

function renderPage(state?: object) {
  const { container } = render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter initialEntries={[{ pathname: "/applications/new", state }]}>
        <Routes>
          <Route path="/applications/new" element={<NewApplication />} />
          <Route path="/applications/:id" element={<p>Detail page</p>} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  return container.querySelector("form")!;
}

async function fillRequired() {
  await userEvent.type(screen.getByPlaceholderText("Company"), "Acme");
  await userEvent.type(screen.getByPlaceholderText("Role"), "Engineer");
}

describe("NewApplication", () => {
  beforeEach(() => {
    post.mockReset();
    localStorage.clear();
    userId = "user-1";
  });

  it("offers every status, including Accepted", () => {
    renderPage();
    const options = screen.getAllByRole("option").map((o) => o.textContent);
    expect(options).toEqual(
      expect.arrayContaining(["Saved", "Applied", "OA", "Interview", "Offer", "Accepted", "Rejected"]),
    );
  });

  it("rejects a company and role that are only spaces", async () => {
    const form = renderPage();
    await userEvent.type(screen.getByPlaceholderText("Company"), "  ");
    await userEvent.type(screen.getByPlaceholderText("Role"), "  ");
    fireEvent.submit(form);
    expect(screen.getByText("Company is required")).toBeInTheDocument();
    expect(screen.getByText("Role is required")).toBeInTheDocument();
    expect(post).not.toHaveBeenCalled();
  });

  it("clears a field's error once the user types in it", async () => {
    const form = renderPage();
    fireEvent.submit(form);
    expect(screen.getByText("Company is required")).toBeInTheDocument();
    await userEvent.type(screen.getByPlaceholderText("Company"), "A");
    expect(screen.queryByText("Company is required")).not.toBeInTheDocument();
  });

  it("creates the application and opens it", async () => {
    post.mockResolvedValue({ data: { id: "42" } });
    const form = renderPage();
    await fillRequired();
    fireEvent.submit(form);
    expect(await screen.findByText("Detail page")).toBeInTheDocument();
    expect(post).toHaveBeenCalledWith(
      "/apps",
      expect.objectContaining({ company: "Acme", role: "Engineer", status: "SAVED", priority: "MEDIUM" }),
    );
  });

  it("keeps the description of an imported job", async () => {
    post.mockResolvedValueOnce({
      data: { company: "Acme", role: "Engineer", description: "Java needed", confidence: 90, warnings: [] },
    });
    post.mockResolvedValueOnce({ data: { id: "42" } });
    const form = renderPage();
    await userEvent.click(screen.getByRole("button", { name: "Import a job" }));
    await userEvent.type(screen.getByPlaceholderText("https://example.com/jobs/123"), "https://jobs.test/1{Enter}");
    expect(await screen.findByDisplayValue("Java needed")).toBeInTheDocument();
    fireEvent.submit(form);
    await screen.findByText("Detail page");
    expect(post).toHaveBeenLastCalledWith("/apps", expect.objectContaining({ jobDescription: "Java needed" }));
  });

  it("gets the description of a job added from Open Jobs", async () => {
    post.mockResolvedValue({
      data: { role: "Other title", jobUrl: "https://acme.test/1", description: "Java needed", confidence: 90 },
    });
    renderPage({ prefillJob: { company: "Acme", role: "Engineer", location: "NYC", jobUrl: "https://short.test/1" } });
    expect(await screen.findByDisplayValue("Java needed")).toBeInTheDocument();
    expect(post).toHaveBeenCalledWith("/apps/import", {
      externalSource: "https://short.test/1",
      descriptionOnly: true,
    });
    expect(screen.getByPlaceholderText("Job URL")).toHaveValue("https://acme.test/1");
    expect(screen.getByPlaceholderText("Role")).toHaveValue("Engineer");
  });

  it("keeps the link and what's typed when the job can't be read", async () => {
    post.mockResolvedValue({
      data: { jobUrl: "https://jobs.test/1", confidence: 0, warnings: ["Could not fetch the page."] },
    });
    renderPage();
    await userEvent.type(screen.getByPlaceholderText("Company"), "Acme");
    await userEvent.click(screen.getByRole("button", { name: "Import a job" }));
    await userEvent.type(screen.getByPlaceholderText("https://example.com/jobs/123"), "https://jobs.test/1{Enter}");
    expect(await screen.findByText(/We couldn't read this job/)).toBeInTheDocument();
    expect(screen.getByPlaceholderText("Job URL")).toHaveValue("https://jobs.test/1");
    expect(screen.getByPlaceholderText("Company")).toHaveValue("Acme");
  });

  it("fills in the form from a job's pasted text", async () => {
    post.mockResolvedValue({
      data: { company: "Acme", role: "Engineer", description: "Acme needs an engineer", confidence: 75, warnings: [] },
    });
    renderPage();
    await userEvent.click(screen.getByRole("button", { name: "Import a job" }));
    await userEvent.type(screen.getByLabelText("Or paste the job's text"), "Acme needs an engineer");
    await userEvent.click(screen.getByRole("button", { name: "Import" }));
    expect(await screen.findByDisplayValue("Engineer")).toBeInTheDocument();
    expect(post).toHaveBeenCalledWith("/apps/import", { externalSource: "", text: "Acme needs an engineer" });
  });

  async function importJob(field: string, value: string, data: object) {
    post.mockResolvedValueOnce({ data: { confidence: 75, warnings: [], ...data } });
    await userEvent.click(screen.getByRole("button", { name: "Import a job" }));
    await userEvent.type(screen.getByLabelText(field), value);
    await userEvent.click(screen.getByRole("button", { name: "Import" }));
    await waitFor(() => expect(screen.queryByLabelText(field)).not.toBeInTheDocument());
  }
  const LINK = "Job Posting URL";
  const TEXT = "Or paste the job's text";
  const linked = { company: "Acme", role: "Engineer", location: "NYC", jobUrl: "https://jobs.test/1", description: "Java" };

  it("drops the last job's link and details when a different job is imported", async () => {
    renderPage();
    await importJob(LINK, "https://jobs.test/1", linked);
    await importJob(TEXT, "Globex", { company: "Globex", role: "Analyst", description: "SQL" });
    expect(screen.getByPlaceholderText("Company")).toHaveValue("Globex");
    expect(screen.getByPlaceholderText("Job URL")).toHaveValue("");
    expect(screen.getByPlaceholderText("Location")).toHaveValue("");
    expect(screen.getByLabelText("Job description")).toHaveValue("SQL");
  });

  it("keeps a link the user typed when a different job is imported", async () => {
    renderPage();
    await importJob(LINK, "https://jobs.test/1", linked);
    await userEvent.clear(screen.getByPlaceholderText("Job URL"));
    await userEvent.type(screen.getByPlaceholderText("Job URL"), "https://mine.test/2");
    await importJob(TEXT, "Globex", { company: "Globex", role: "Analyst", description: "SQL" });
    expect(screen.getByPlaceholderText("Job URL")).toHaveValue("https://mine.test/2");
  });

  it.each([
    ["the link couldn't be read", { jobUrl: "https://jobs.test/1" }],
    ["it's the same job", linked],
  ])("keeps the link when text is pasted after it and %s", async (_, first) => {
    renderPage();
    await importJob(LINK, "https://jobs.test/1", first);
    await importJob(TEXT, "Acme", { company: "Acme", role: "engineer", description: "Full text" });
    expect(screen.getByPlaceholderText("Job URL")).toHaveValue("https://jobs.test/1");
    expect(screen.getByLabelText("Job description")).toHaveValue("Full text");
  });

  it("drops an Open Jobs link when a different job is imported", async () => {
    post.mockResolvedValueOnce({ data: { jobUrl: "https://acme.test/1", description: "Java", confidence: 90 } });
    renderPage({ prefillJob: { company: "Acme", role: "Engineer", location: "NYC", jobUrl: "https://short.test/1" } });
    await screen.findByDisplayValue("https://acme.test/1");
    await importJob(TEXT, "Globex", { company: "Globex", role: "Analyst", description: "SQL" });
    expect(screen.getByPlaceholderText("Job URL")).toHaveValue("");
  });

  const KEPT = "We kept your unfinished application.";
  const company = () => screen.getByPlaceholderText("Company");

  it("keeps an unfinished import, and still knows which details came from it", async () => {
    renderPage();
    await importJob(LINK, "https://jobs.test/1", linked);
    cleanup();
    renderPage();
    expect(screen.getByText(KEPT)).toBeInTheDocument();
    expect(company()).toHaveValue("Acme");
    await importJob(TEXT, "Globex", { company: "Globex", role: "Analyst" });
    expect(screen.getByPlaceholderText("Job URL")).toHaveValue("");
  });

  it("forgets the draft after two days", async () => {
    renderPage();
    await fillRequired();
    cleanup();
    const now = Date.now();
    const clock = vi.spyOn(Date, "now").mockReturnValue(now + 47 * 60 * 60 * 1000);
    expect(applicationDraft.load("user-1")).not.toBeNull();
    clock.mockReturnValue(now + 49 * 60 * 60 * 1000);
    renderPage();
    clock.mockRestore();
    expect(company()).toHaveValue("");
    expect(screen.queryByText(KEPT)).not.toBeInTheDocument();
  });

  it("forgets the draft once the application is created", async () => {
    post.mockResolvedValue({ data: { id: "42" } });
    const form = renderPage();
    await fillRequired();
    fireEvent.submit(form);
    await screen.findByText("Detail page");
    cleanup();
    renderPage();
    expect(company()).toHaveValue("");
  });

  it("starts over", async () => {
    renderPage();
    await fillRequired();
    cleanup();
    renderPage();
    await userEvent.click(screen.getByRole("button", { name: "Start over" }));
    expect(company()).toHaveValue("");
    cleanup();
    renderPage();
    expect(screen.queryByText(KEPT)).not.toBeInTheDocument();
  });

  it("doesn't show one account's draft to another", async () => {
    renderPage();
    await fillRequired();
    cleanup();
    userId = "user-2";
    renderPage();
    expect(company()).toHaveValue("");
  });

  it("starts with the Open Jobs job, and keeps edits to it after a refresh", async () => {
    post.mockResolvedValue({ data: { description: "Java", confidence: 50 } });
    renderPage();
    await fillRequired();
    cleanup();
    const state = { prefillJob: { company: "Globex", role: "Analyst", location: "NYC", jobUrl: "https://short.test/1" } };
    renderPage(state);
    expect(company()).toHaveValue("Globex");
    await screen.findByDisplayValue("Java");
    await userEvent.type(company(), " Inc");
    cleanup();
    renderPage(state);
    expect(company()).toHaveValue("Globex Inc");
    expect(post).toHaveBeenCalledTimes(1);
  });

  it("says why less was filled in at the daily limit", async () => {
    renderPage();
    await importJob(TEXT, "Acme", { description: "Acme needs an engineer", confidence: 0, warnings: ["You've reached today's limit."] });
    expect(screen.getByText("You've reached today's limit.")).toBeInTheDocument();
    expect(screen.getByText(/Type in the details we couldn't find/)).toBeInTheDocument();
  });

  it("shows the server's error next to the field it belongs to", async () => {
    post.mockRejectedValue({
      response: { data: { errors: { jobUrl: "Job URL must start with http:// or https://" } } },
    });
    const form = renderPage();
    await fillRequired();
    await userEvent.type(screen.getByPlaceholderText("Job URL"), "javascript:alert(1)");
    fireEvent.submit(form);
    expect(
      await screen.findByText("Job URL must start with http:// or https://"),
    ).toBeInTheDocument();
    expect(screen.queryByText("Detail page")).not.toBeInTheDocument();
  });

  it("shows a server error that isn't about one field", async () => {
    post.mockRejectedValue({ response: { data: { message: "Something broke" } } });
    const form = renderPage();
    await fillRequired();
    fireEvent.submit(form);
    expect(await screen.findByText("Something broke")).toBeInTheDocument();
  });
});
