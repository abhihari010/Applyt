import { afterEach, expect, it, vi } from "vitest";
import { pathAfterLogin, proIntent } from "./proIntent";

afterEach(() => {
  vi.useRealTimers();
  localStorage.clear();
});

it("leads to checkout once after choosing Pro", () => {
  proIntent.save();

  expect(pathAfterLogin()).toBe("/settings?tab=plan&checkout=start");
  expect(pathAfterLogin()).toBe("/dashboard");
});

it("forgets the choice after a day", () => {
  vi.useFakeTimers();
  proIntent.save();
  vi.advanceTimersByTime(24 * 60 * 60 * 1000);

  expect(pathAfterLogin()).toBe("/dashboard");
});
