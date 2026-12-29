import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { Link, MemoryRouter } from "react-router-dom";
import { expect, it, vi } from "vitest";
import { AuthContext } from "../AuthContext";
import { authValue, testUser } from "../test/authValue";
import Settings from "./Settings";

vi.mock("../components/PlanSettings", () => ({ default: () => <p>Plan tab</p> }));
vi.mock("../components/AppShell", () => ({
  AppShell: ({ children }: { children: React.ReactNode }) => <>{children}</>,
  PageHeader: () => null,
}));

it("switches to the plan when a link to it is clicked from Settings, even twice", async () => {
  render(
    <AuthContext.Provider value={authValue({ user: testUser })}>
      <MemoryRouter initialEntries={["/settings"]}>
        <Link to="/settings?tab=plan">Upgrade</Link>
        <Settings />
      </MemoryRouter>
    </AuthContext.Provider>,
  );

  for (let i = 0; i < 2; i++) {
    expect(screen.queryByText("Plan tab")).not.toBeInTheDocument();
    await userEvent.click(screen.getByText("Upgrade"));
    expect(screen.getByText("Plan tab")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: /profile/i }));
  }
});
