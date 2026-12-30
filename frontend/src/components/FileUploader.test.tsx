import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, expect, it, vi } from "vitest";
import api from "../api";
import FileUploader from "./FileUploader";

vi.mock("../api", () => ({ default: { post: vi.fn() } }));
const post = vi.mocked(api.post);
beforeEach(() => void post.mockReset());

const pick = async (container: HTMLElement, size: number) => {
  const file = new File(["x"], "cv.pdf", { type: "application/pdf" });
  Object.defineProperty(file, "size", { value: size });
  await userEvent.upload(container.querySelector("input")!, file);
};

it("offers no upload once the application has 10 files", () => {
  const { container } = render(<FileUploader applicationId="1" fileCount={10} />);
  expect(screen.getByText(/Delete one to add another/)).toBeInTheDocument();
  expect(container.querySelector("input")).toBeNull();
});

it("refuses a file over 10 MB before uploading it", async () => {
  const { container } = render(<FileUploader applicationId="1" fileCount={9} />);
  await pick(container, 10 * 1024 * 1024 + 1);
  expect(screen.getByText(/too large/)).toBeInTheDocument();
  expect(screen.queryByRole("button", { name: "Upload" })).not.toBeInTheDocument();
});

it("shows the server's reason when an upload is refused", async () => {
  post.mockRejectedValue({ message: "Request failed", response: { data: { message: "File type not allowed" } } });
  const { container } = render(<FileUploader applicationId="1" fileCount={0} />);
  await pick(container, 1024);
  await userEvent.click(screen.getByRole("button", { name: "Upload" }));
  expect(await screen.findByText("File type not allowed")).toBeInTheDocument();
});
