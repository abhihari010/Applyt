import { FormEvent, KeyboardEvent, ReactNode, useEffect, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { AnimatePresence, motion, useReducedMotion } from "framer-motion";
import {
  ArrowRightLeft,
  ArrowUp,
  BellRing,
  Bot,
  Check,
  Loader2,
  MessageSquareText,
  RotateCcw,
  StickyNote,
  X,
} from "lucide-react";
import { Link } from "react-router-dom";
import { agentApi, billingApi, PendingAction } from "../api";
import { useAuth } from "../hooks/useAuth";

type Turn =
  | { id: string; role: "user"; text: string }
  | { id: string; role: "assistant"; text: string; actions: PendingAction[] }
  | { id: string; role: "error"; text: string; retry?: string; outOfMessages?: boolean };

type ActionState = "pending" | "working" | "confirmed" | "dismissed" | "expired" | "gone" | "failed";

// The server remembers the conversation under id. The turns are only for display.
type Thread = { id: string; turns: Turn[]; actionStates: Record<string, ActionState> };

const newId = () => crypto.randomUUID();
const emptyThread = (): Thread => ({ id: newId(), turns: [], actionStates: {} });

const SUGGESTIONS = [
  "How is my job search going?",
  "Which of my HIGH priority apps are still APPLIED?",
  "Find open backend roles for me",
];

const ACTION_ICON = {
  UPDATE_STATUS: ArrowRightLeft,
  ADD_NOTE: StickyNote,
  CREATE_REMINDER: BellRing,
};

const MAX_MESSAGE = 2000;

// The thread lives in sessionStorage, per user, so it survives a reload
// but not closing the tab or switching accounts.
function loadThread(key: string): Thread {
  try {
    const saved = JSON.parse(sessionStorage.getItem(key) ?? "null") as Thread | null;
    if (!saved?.id) return emptyThread();
    // A request in flight when the page reloaded may or may not have run, so say so.
    // Trying again is safe: the server runs each action at most once.
    const actionStates = Object.fromEntries(
      Object.entries(saved.actionStates).map(([id, state]) => [id, state === "working" ? "failed" : state]),
    ) as Record<string, ActionState>;
    return { id: saved.id, turns: saved.turns, actionStates };
  } catch {
    return emptyThread();
  }
}

type ChatError = { response?: { status?: number; data?: { error?: string; code?: string } } };

function errorMessage({ response }: ChatError): string {
  if (!response) return "Couldn't reach the server. Check your connection and try again.";
  // The server says whether it's the per-minute or the monthly limit.
  if (response.status === 429) return response.data?.error ?? "Too many requests. Please try again later.";
  return "The assistant couldn't answer that. Try again.";
}

export default function AssistantPanel() {
  const { user } = useAuth();
  const storageKey = `assistant:${user?.id ?? "anonymous"}`;
  const openKey = `${storageKey}:open`;

  const [open, setOpen] = useState(() => sessionStorage.getItem(openKey) === "1");
  const [thread, setThread] = useState<Thread>(() => loadThread(storageKey));
  const [draft, setDraft] = useState("");
  const [sending, setSending] = useState(false);

  const queryClient = useQueryClient();
  const usageKey = ["assistantUsage", user?.id];
  const { data: usage } = useQuery({
    queryKey: usageKey,
    queryFn: () => agentApi.usage().then((res) => res.data),
    enabled: open,
  });
  // Only people who can upgrade are offered it: not Pro users, and nobody if Stripe isn't set up.
  const { data: billing } = useQuery({
    queryKey: ["billing", user?.id],
    queryFn: () => billingApi.get().then((res) => res.data),
    enabled: open && thread.turns.some((turn) => turn.role === "error" && turn.outOfMessages),
  });
  const reduceMotion = useReducedMotion();
  const logRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLTextAreaElement>(null);
  const launcherRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    sessionStorage.setItem(storageKey, JSON.stringify(thread));
  }, [storageKey, thread]);

  useEffect(() => {
    sessionStorage.setItem(openKey, open ? "1" : "0");
    if (open) inputRef.current?.focus();
  }, [openKey, open]);

  // Keep the newest message in view.
  useEffect(() => {
    if (logRef.current) logRef.current.scrollTop = logRef.current.scrollHeight;
  }, [thread.turns.length, sending]);

  const close = () => {
    setOpen(false);
    // The launcher only exists once the panel is gone, so wait a frame before focusing it.
    requestAnimationFrame(() => launcherRef.current?.focus());
  };

  const addTurn = (turn: Turn) => setThread((t) => ({ ...t, turns: [...t.turns, turn] }));

  const setActionState = (id: string, state: ActionState) =>
    setThread((t) => ({ ...t, actionStates: { ...t.actionStates, [id]: state } }));

  const ask = async (message: string) => {
    setSending(true);
    try {
      const { data } = await agentApi.chat(message, thread.id);
      setThread((t) => ({
        ...t,
        turns: [...t.turns, { id: newId(), role: "assistant", text: data.response, actions: data.pendingActions }],
        actionStates: {
          ...t.actionStates,
          ...Object.fromEntries(data.pendingActions.map((a) => [a.id, "pending" as const])),
        },
      }));
    } catch (error) {
      const chatError = error as ChatError;
      // Retrying can't work until next month.
      const outOfMessages = chatError.response?.data?.code === "MONTHLY_LIMIT";
      addTurn({
        id: newId(),
        role: "error",
        text: errorMessage(chatError),
        retry: outOfMessages ? undefined : message,
        outOfMessages,
      });
    } finally {
      setSending(false);
      // Failed messages can count too.
      void queryClient.invalidateQueries({ queryKey: usageKey });
      inputRef.current?.focus();
    }
  };

  const send = (text: string) => {
    const message = text.trim();
    if (!message || sending) return;
    addTurn({ id: newId(), role: "user", text: message });
    setDraft("");
    void ask(message);
  };

  const retry = (turnId: string, message: string) => {
    if (sending) return;
    setThread((t) => ({ ...t, turns: t.turns.filter((turn) => turn.id !== turnId) }));
    void ask(message);
  };

  const decide = async (action: PendingAction, decision: "confirm" | "reject") => {
    setActionState(action.id, "working");
    try {
      await agentApi[decision](action.id);
      setActionState(action.id, decision === "confirm" ? "confirmed" : "dismissed");
      // A confirmed change can touch applications, notes, reminders, activity and analytics.
      if (decision === "confirm") void queryClient.invalidateQueries();
    } catch (error) {
      const status = (error as { response?: { status?: number } }).response?.status;
      setActionState(action.id, status === 404 ? "gone" : "failed");
    }
  };

  const onSubmit = (event: FormEvent) => {
    event.preventDefault();
    send(draft);
  };

  const onInputKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      send(draft);
    }
  };

  const slide = reduceMotion ? 0 : 24;

  return (
    <>
      {!open && (
        <button
          ref={launcherRef}
          type="button"
          onClick={() => setOpen(true)}
          aria-expanded={false}
          aria-controls="assistant-panel"
          className="applet-button fixed bottom-5 right-5 z-40 inline-flex min-h-12 items-center gap-2 rounded-full bg-neutral-900 px-5 text-sm font-semibold text-white shadow-soft-lg hover:bg-brand-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-brand-600 focus-visible:ring-offset-2"
        >
          <MessageSquareText className="h-4 w-4" aria-hidden="true" />
          Ask Applyt
        </button>
      )}

      <AnimatePresence initial={false}>
        {open && (
          <motion.aside
            id="assistant-panel"
            aria-label="Assistant"
            onKeyDown={(event) => event.key === "Escape" && close()}
            initial={{ opacity: 0, x: slide }}
            animate={{ opacity: 1, x: 0 }}
            exit={{ opacity: 0, x: slide }}
            transition={{ duration: 0.2, ease: [0.23, 1, 0.32, 1] }}
            className="fixed inset-0 z-40 flex flex-col bg-white sm:inset-auto sm:bottom-3 sm:right-3 sm:top-3 sm:w-[26rem] sm:rounded-xl sm:border sm:border-neutral-200 sm:shadow-soft-lg"
          >
            <header className="flex items-center gap-3 border-b border-neutral-200 px-4 py-3">
              <span className="rounded-lg border border-brand-200 bg-brand-50 p-2 text-brand-700">
                <Bot className="h-4 w-4" aria-hidden="true" />
              </span>
              <div className="min-w-0 flex-1">
                <h2 className="text-sm font-semibold text-neutral-950">Assistant</h2>
                <p className="text-xs text-neutral-600">Changes only happen when you confirm them</p>
              </div>
              <button
                type="button"
                onClick={() => setThread(emptyThread())}
                disabled={thread.turns.length === 0 || sending}
                className="icon-button"
                aria-label="Start a new conversation"
                title="New conversation"
              >
                <RotateCcw className="h-4 w-4" aria-hidden="true" />
              </button>
              <button type="button" onClick={close} className="icon-button" aria-label="Close assistant">
                <X className="h-4 w-4" aria-hidden="true" />
              </button>
            </header>

            <div ref={logRef} role="log" aria-live="polite" className="flex-1 space-y-5 overflow-y-auto px-4 py-5">
              {thread.turns.length === 0 && !sending && <EmptyThread onPick={send} />}

              {thread.turns.map((turn) => {
                if (turn.role === "user") {
                  return (
                    <div key={turn.id} className="flex justify-end">
                      <p className="max-w-[85%] whitespace-pre-wrap break-words rounded-2xl rounded-br-md bg-neutral-900 px-3.5 py-2 text-sm leading-6 text-white">
                        {turn.text}
                      </p>
                    </div>
                  );
                }
                if (turn.role === "error") {
                  const { retry: message } = turn;
                  return (
                    <div
                      key={turn.id}
                      role="alert"
                      className="flex items-start justify-between gap-3 rounded-lg border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800"
                    >
                      <span className="py-1">{turn.text}</span>
                      {message && (
                        <button
                          type="button"
                          onClick={() => retry(turn.id, message)}
                          disabled={sending}
                          className="shrink-0 rounded-md px-2 py-1 font-semibold underline-offset-2 hover:underline disabled:opacity-50"
                        >
                          Retry
                        </button>
                      )}
                      {turn.outOfMessages && billing?.canUpgrade && (
                        <Link
                          to="/settings?tab=plan"
                          onClick={close}
                          className="shrink-0 rounded-md px-2 py-1 font-semibold underline underline-offset-2"
                        >
                          Upgrade to Pro
                        </Link>
                      )}
                    </div>
                  );
                }
                return (
                  <div key={turn.id} className="space-y-3">
                    <FormattedText text={turn.text} />
                    {turn.actions.map((action) => (
                      <ActionItem
                        key={action.id}
                        action={action}
                        state={thread.actionStates[action.id] ?? "pending"}
                        onDecide={decide}
                      />
                    ))}
                  </div>
                );
              })}

              {sending && <Thinking />}
            </div>

            <form onSubmit={onSubmit} className="border-t border-neutral-200 p-3">
              <div className="flex items-end gap-2">
                <label htmlFor="assistant-input" className="sr-only">
                  Message the assistant
                </label>
                <textarea
                  id="assistant-input"
                  ref={inputRef}
                  value={draft}
                  onChange={(event) => setDraft(event.target.value)}
                  onKeyDown={onInputKeyDown}
                  rows={2}
                  maxLength={MAX_MESSAGE}
                  placeholder="Ask about your applications…"
                  className="field max-h-40 resize-none leading-6 placeholder:text-neutral-500"
                />
                <button
                  type="submit"
                  disabled={sending || draft.trim() === ""}
                  className="btn-primary min-w-11 px-3"
                  aria-label="Send message"
                >
                  <ArrowUp className="h-4 w-4" aria-hidden="true" />
                </button>
              </div>
              <div className="mt-2 flex flex-wrap justify-between gap-x-3 text-xs text-neutral-600">
                <p>Enter to send, Shift+Enter for a new line</p>
                {usage && (
                  <p className="tabular-nums">
                    {usage.used} of {usage.limit} messages this month
                  </p>
                )}
              </div>
            </form>
          </motion.aside>
        )}
      </AnimatePresence>
    </>
  );
}

function EmptyThread({ onPick }: { onPick: (text: string) => void }) {
  return (
    <div className="pt-2">
      <h3 className="text-base font-semibold text-neutral-950">Ask about your search</h3>
      <p className="mt-1.5 text-sm leading-6 text-neutral-700">
        I can read your applications, notes and open jobs. If I suggest a change, like a new status or a
        reminder, nothing happens until you confirm it.
      </p>
      <div className="mt-5 space-y-2">
        {SUGGESTIONS.map((suggestion) => (
          <button
            key={suggestion}
            type="button"
            onClick={() => onPick(suggestion)}
            className="btn-secondary w-full justify-start text-left font-medium"
          >
            {suggestion}
          </button>
        ))}
      </div>
    </div>
  );
}

function Thinking() {
  return (
    <div className="flex items-center gap-1.5 py-2" aria-label="Assistant is thinking">
      {[0, 1, 2].map((dot) => (
        <span
          key={dot}
          className="h-1.5 w-1.5 animate-pulse rounded-full bg-neutral-400"
          style={{ animationDelay: `${dot * 160}ms` }}
        />
      ))}
    </div>
  );
}

function ActionItem({
  action,
  state,
  onDecide,
}: {
  action: PendingAction;
  state: ActionState;
  onDecide: (action: PendingAction, decision: "confirm" | "reject") => void;
}) {
  const Icon = ACTION_ICON[action.type];
  // Past its expiry the server will refuse it, so don't offer buttons that can only fail.
  const shown = state === "pending" && Date.parse(action.expiresAt) < Date.now() ? "expired" : state;
  const working = shown === "working";

  return (
    <div className="rounded-lg border border-neutral-200 bg-neutral-50 p-3">
      <div className="flex gap-2.5">
        <Icon className="mt-0.5 h-4 w-4 shrink-0 text-brand-700" aria-hidden="true" />
        <p className="text-sm leading-6 text-neutral-900">{action.summary}</p>
      </div>

      {(shown === "pending" || working || shown === "failed") && (
        <>
          {shown === "failed" && (
            <p className="mt-2 text-sm text-red-700" role="alert">
              We couldn't tell if that went through. It's safe to try again.
            </p>
          )}
          <div className="mt-3 flex gap-2">
            <button
              type="button"
              onClick={() => onDecide(action, "confirm")}
              disabled={working}
              className="btn-primary"
            >
              {working ? <Loader2 className="h-4 w-4 animate-spin" aria-hidden="true" /> : <Check className="h-4 w-4" aria-hidden="true" />}
              Confirm
            </button>
            <button
              type="button"
              onClick={() => onDecide(action, "reject")}
              disabled={working}
              className="btn-ghost"
            >
              Dismiss
            </button>
          </div>
        </>
      )}

      {shown === "confirmed" && (
        <p className="mt-2 flex items-center gap-1.5 text-sm font-medium text-green-800">
          <Check className="h-4 w-4" aria-hidden="true" />
          Done
        </p>
      )}
      {shown === "dismissed" && <p className="mt-2 text-sm text-neutral-600">Dismissed</p>}
      {/* A 404 can mean an earlier try worked, so don't suggest asking again: that could make a duplicate. */}
      {shown === "gone" && (
        <p className="mt-2 text-sm text-amber-800" role="alert">
          This was already handled or has expired. Check the application before asking again.
        </p>
      )}
      {shown === "expired" && (
        <p className="mt-2 text-sm text-amber-800">This expired. Ask again if you still want it.</p>
      )}
    </div>
  );
}

// Model replies use a little Markdown: **bold** and bullet or numbered lists. Render just that.
// React escapes the text, so a reply can never inject HTML.
const LIST_ITEM = /^\s*(?:[*-]|\d+\.)\s+(.*)$/;

function inline(text: string): ReactNode[] {
  return text.split(/(\*\*[^*]+\*\*)/g).map((part, i) =>
    part.length > 4 && part.startsWith("**") && part.endsWith("**") ? (
      <strong key={i} className="font-semibold text-neutral-950">
        {part.slice(2, -2)}
      </strong>
    ) : (
      part
    ),
  );
}

export function FormattedText({ text }: { text: string }) {
  const blocks: ReactNode[] = [];
  let paragraph: string[] = [];
  let list: string[] = [];
  let ordered = false;

  const flush = () => {
    if (paragraph.length) {
      blocks.push(<p key={blocks.length}>{inline(paragraph.join(" "))}</p>);
      paragraph = [];
    }
    if (list.length) {
      const items = list.map((item, i) => <li key={i}>{inline(item)}</li>);
      blocks.push(
        ordered ? (
          <ol key={blocks.length} className="list-decimal space-y-1 pl-5">{items}</ol>
        ) : (
          <ul key={blocks.length} className="list-disc space-y-1 pl-5">{items}</ul>
        ),
      );
      list = [];
    }
  };

  for (const line of text.split("\n")) {
    const item = line.match(LIST_ITEM);
    if (item) {
      if (paragraph.length) flush();
      if (list.length === 0) ordered = /^\s*\d/.test(line);
      list.push(item[1]);
    } else if (line.trim() === "") {
      flush();
    } else {
      if (list.length) flush();
      paragraph.push(line.trim());
    }
  }
  flush();

  return <div className="space-y-2 text-sm leading-6 text-neutral-800">{blocks}</div>;
}
