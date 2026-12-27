// Remembers that a visitor chose Pro while they sign up. It's in localStorage because the email link opens a new tab.
const KEY = "pro_intent";
const MAX_AGE_MS = 24 * 60 * 60 * 1000;

export const proIntent = {
  save: () => localStorage.setItem(KEY, String(Date.now())),
  clear: () => localStorage.removeItem(KEY),
};

/** Where to go after login. Forgets the choice, so only the first login leads to checkout. */
export function pathAfterLogin() {
  const chosenAt = Number(localStorage.getItem(KEY));
  proIntent.clear();
  return Date.now() - chosenAt < MAX_AGE_MS ? "/settings?tab=plan&checkout=start" : "/dashboard";
}
