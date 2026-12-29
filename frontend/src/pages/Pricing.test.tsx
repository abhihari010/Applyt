import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { expect, it } from "vitest";
import { AuthContext } from "../AuthContext";
import { authValue, testUser } from "../test/authValue";
import { pathAfterLogin } from "../proIntent";
import Pricing from "./Pricing";

const renderPricing = (overrides = {}) =>
  render(
    <AuthContext.Provider value={authValue(overrides)}>
      <MemoryRouter>
        <Pricing />
      </MemoryRouter>
    </AuthContext.Provider>,
  );

it("shows visitors the price and sends them to sign up", () => {
  renderPricing();

  expect(screen.getByText("$8")).toBeInTheDocument();
  expect(screen.getByRole("link", { name: "Sign up to get Pro" })).toHaveAttribute("href", "/signup");
});

it("remembers the plan a visitor chose last", async () => {
  renderPricing();

  await userEvent.click(screen.getByRole("link", { name: "Sign up to get Pro" }));
  expect(pathAfterLogin()).toContain("checkout=start");

  await userEvent.click(screen.getByRole("link", { name: "Sign up to get Pro" }));
  await userEvent.click(screen.getByRole("link", { name: "Start free" }));
  expect(pathAfterLogin()).toBe("/dashboard");
});

it("sends signed-in users to their plan", () => {
  renderPricing({ user: testUser });

  expect(screen.getByRole("link", { name: "Go to your plan" })).toHaveAttribute("href", "/settings?tab=plan");
});
