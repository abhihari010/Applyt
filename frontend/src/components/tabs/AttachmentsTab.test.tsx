import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { expect, it, vi } from "vitest";
import api from "../../api";
import AttachmentsTab from "./AttachmentsTab";

it("downloads from the address the server has", async () => {
  const get = vi.spyOn(api, "get").mockResolvedValue({ data: { downloadUrl: "https://r2.test/cv" } });
  const open = vi.spyOn(window, "open").mockReturnValue(null);
  const file = { id: "7", fileName: "cv.pdf", sizeBytes: 1024, uploadedAt: "2026-12-30T12:00:00Z" };
  render(
    <QueryClientProvider client={new QueryClient()}>
      <AttachmentsTab applicationId="1" attachments={[file]} />
    </QueryClientProvider>,
  );
  await userEvent.click(screen.getByRole("button", { name: "Download cv.pdf" }));
  expect(get).toHaveBeenCalledWith("/attachments/7/download-url");
  await waitFor(() => expect(open).toHaveBeenCalledWith("https://r2.test/cv", "_blank"));
});
