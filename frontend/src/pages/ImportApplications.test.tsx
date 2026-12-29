import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, expect, it, vi } from "vitest";
import api from "../api";
import ImportApplications from "./ImportApplications";

vi.mock("../api", () => ({ default: { post: vi.fn() } }));
vi.mock("../components/AppShell", async (original) => ({
  ...(await original<typeof import("../components/AppShell")>()),
  AppShell: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));

const preview = {
  sheets: ["2025", "2026"],
  sheet: 1,
  rowCount: 2,
  columns: [
    { name: "Name", field: "NOTE", samples: ["Acme"] },
    { name: "Role", field: "ROLE", samples: ["Engineer"] },
    { name: "Salary", field: "NOTE", samples: [] },
  ],
};

const choose = (name = "apps.xlsx") =>
  userEvent.upload(screen.getByLabelText(/click to upload|apps/i), new File(["x"], name), {
    applyAccept: false,
  });

beforeEach(() => {
  vi.clearAllMocks();
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <ImportApplications />
      </MemoryRouter>
    </QueryClientProvider>,
  );
});

it("lets the user fix the columns, then imports with their choices", async () => {
  vi.mocked(api.post).mockResolvedValueOnce({ data: preview });
  await choose();

  const button = await screen.findByRole("button", { name: "Import 2 rows" });
  expect(button).toBeDisabled();
  expect(screen.getByText(/which column has the company/)).toBeInTheDocument();
  await userEvent.selectOptions(screen.getByLabelText("Where Name goes"), "COMPANY");

  vi.mocked(api.post).mockResolvedValueOnce({
    data: {
      successCount: 1,
      errorCount: 0,
      skippedCount: 1,
      totalProcessed: 2,
      errors: [],
      warnings: [{ rowNumber: 3, message: "Check the date" }],
    },
  });
  await userEvent.click(button);

  expect(await screen.findByText("Imported, but check these (1)")).toBeInTheDocument();
  expect(screen.getByText("Row 3:")).toBeInTheDocument();
  const [path, body] = vi.mocked(api.post).mock.calls[1];
  expect(path).toBe("/applications/import/csv");
  expect((body as FormData).get("fields")).toBe("COMPANY,ROLE,NOTE");
  expect((body as FormData).get("sheet")).toBe("1");
});

it("saves a row once the user fills in its role", async () => {
  vi.mocked(api.post).mockResolvedValueOnce({
    data: { ...preview, columns: [{ ...preview.columns[0], field: "COMPANY" }, preview.columns[1]] },
  });
  await choose();
  const problem = { rowNumber: 3, message: "Role is required", fixable: true, company: "Globex", role: null };
  const other = { rowNumber: 4, message: "Too long", fixable: false };
  vi.mocked(api.post).mockResolvedValueOnce({
    data: { successCount: 1, errorCount: 2, skippedCount: 0, totalProcessed: 3, errors: [problem, other], warnings: [] },
  });
  await userEvent.click(await screen.findByRole("button", { name: "Import 2 rows" }));

  expect(await screen.findByText("Globex")).toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Import 0 rows" })).toBeDisabled();
  await userEvent.type(screen.getByLabelText("Row 3 role"), "Analyst");
  vi.mocked(api.post).mockResolvedValueOnce({
    data: { successCount: 1, errorCount: 0, skippedCount: 0, totalProcessed: 1, errors: [], warnings: [] },
  });
  await userEvent.click(screen.getByRole("button", { name: "Import 1 row" }));

  expect(await screen.findByText("Not imported (1)")).toBeInTheDocument();
  expect(screen.queryByText("Globex")).not.toBeInTheDocument();
  expect(screen.getByText("Successful").previousSibling).toHaveTextContent("2");
  expect((vi.mocked(api.post).mock.calls[2][1] as FormData).get("fixes")).toBe('{"3":{"role":"Analyst"}}');
});

it("reads another sheet when the user picks it", async () => {
  vi.mocked(api.post).mockResolvedValue({ data: preview });
  await choose();
  await userEvent.selectOptions(await screen.findByLabelText("Sheet"), "2025");
  expect((vi.mocked(api.post).mock.calls[1][1] as FormData).get("sheet")).toBe("0");
});

it("says why a file can't be read", async () => {
  vi.mocked(api.post).mockRejectedValue({ response: { data: { error: "This file has no rows" } } });
  await choose();
  expect(await screen.findByText("This file has no rows")).toBeInTheDocument();

  await choose("resume.pdf");
  expect(screen.getByText("Please select a CSV or Excel file")).toBeInTheDocument();
  expect(api.post).toHaveBeenCalledTimes(1);
});
