import { render, screen } from "@testing-library/react";
import { MemoryRouter, Route, Routes, useLocation } from "react-router-dom";
import { beforeEach, expect, it, vi } from "vitest";
import { AuthContext } from "../AuthContext";
import { proIntent } from "../proIntent";
import { authValue } from "../test/authValue";
import OAuth2Redirect from "./OAuth2Redirect";

function Address() {
  const { pathname, search } = useLocation();
  return <p>{pathname + search}</p>;
}

const renderRedirect = (oauthLogin = vi.fn().mockResolvedValue(undefined)) =>
  render(
    <AuthContext.Provider value={authValue({ oauthLogin })}>
      <MemoryRouter initialEntries={["/oauth2/redirect?code=abc"]}>
        <Routes>
          <Route path="/oauth2/redirect" element={<OAuth2Redirect />} />
          <Route path="*" element={<Address />} />
        </Routes>
      </MemoryRouter>
    </AuthContext.Provider>,
  );

beforeEach(() => localStorage.clear());

it("goes to the dashboard after a Google or GitHub login", async () => {
  renderRedirect();
  expect(await screen.findByText("/dashboard")).toBeInTheDocument();
});

it("goes to checkout if the visitor chose Pro first", async () => {
  proIntent.save();
  renderRedirect();
  expect(await screen.findByText("/settings?tab=plan&checkout=start")).toBeInTheDocument();
});

it("goes back to login when the login fails", async () => {
  renderRedirect(vi.fn().mockRejectedValue(new Error()));
  expect(await screen.findByText("/login?error=oauth_failed")).toBeInTheDocument();
});
