import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { expect, it, vi } from "vitest";
import { contactsApi } from "../../api";
import ContactsTab from "./ContactsTab";

vi.mock("../../api", () => ({ contactsApi: { create: vi.fn(), delete: vi.fn() } }));

it("saves the title and a LinkedIn link typed without https", async () => {
  vi.mocked(contactsApi.create).mockResolvedValue({} as never);
  render(
    <QueryClientProvider client={new QueryClient()}>
      <ContactsTab applicationId="a1" contacts={[]} />
    </QueryClientProvider>,
  );
  await userEvent.click(screen.getByRole("button", { name: "Add Contact" }));
  await userEvent.type(screen.getByPlaceholderText("Name *"), "Ana Ruiz");
  await userEvent.type(screen.getByPlaceholderText("Title"), "Recruiter");
  await userEvent.type(screen.getByPlaceholderText("LinkedIn URL"), "linkedin.com/in/ana");
  await userEvent.click(screen.getByRole("button", { name: "Save" }));
  await waitFor(() =>
    expect(contactsApi.create).toHaveBeenCalledWith(
      "a1",
      expect.objectContaining({ title: "Recruiter", linkedinUrl: "https://linkedin.com/in/ana" }),
    ),
  );
});
