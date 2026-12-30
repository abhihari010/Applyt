// Keeps an unfinished application, so a refresh or a closed tab doesn't lose it.
// It's in localStorage because closing the tab clears sessionStorage.
const MAX_AGE_MS = 2 * 24 * 60 * 60 * 1000;

const keyFor = (userId: string) => `application_draft:${userId}`;

export const applicationDraft = {
  save(userId: string, draft: object) {
    try {
      localStorage.setItem(keyFor(userId), JSON.stringify({ savedAt: Date.now(), draft }));
    } catch {
      // Storage is full or turned off. The form still works without a draft.
    }
  },
  load<T>(userId: string): T | null {
    try {
      const saved = JSON.parse(localStorage.getItem(keyFor(userId)) ?? "null");
      if (saved?.draft?.form && Date.now() - saved.savedAt < MAX_AGE_MS) return saved.draft;
    } catch {
      // Unreadable, so start fresh.
    }
    applicationDraft.clear(userId);
    return null;
  },
  clear(userId: string) {
    try {
      localStorage.removeItem(keyFor(userId));
    } catch {
      // Nothing to clear if storage is turned off.
    }
  },
};
