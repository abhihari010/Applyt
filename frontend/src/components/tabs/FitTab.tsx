import { ReactNode, useState } from "react";
import { useIsMutating, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link } from "react-router-dom";
import { CheckCircle2, CircleDashed, HelpCircle, LucideIcon, PencilLine, XCircle } from "lucide-react";
import { billingApi, Fit, fitApi, resumeApi } from "../../api";
import { useAuth } from "../../hooks/useAuth";
import ConfirmDeleteModal from "../ConfirmDeleteModal";
import TextLimit, { TEXT_LIMIT } from "../TextLimit";

type ApiError = { response?: { status?: number; data?: { error?: string; message?: string; code?: string } } };

export default function FitTab({ applicationId }: { applicationId: string }) {
  const { user } = useAuth();
  const queryClient = useQueryClient();
  const fitKey = ["fit", applicationId];
  const resumeKey = ["resume", user?.id];

  const fit = useQuery({ queryKey: fitKey, queryFn: () => fitApi.get(applicationId).then((res) => res.data) });
  const resume = useQuery({ queryKey: resumeKey, queryFn: () => resumeApi.get().then((res) => res.data.content) });
  const refresh = () =>
    Promise.all([
      queryClient.invalidateQueries({ queryKey: ["fit"] }),
      queryClient.invalidateQueries({ queryKey: resumeKey }),
    ]);

  const checkKey = ["fitCheck", applicationId];
  const check = useMutation({
    mutationKey: checkKey,
    mutationFn: () => fitApi.check(applicationId).then((res) => res.data),
    onSuccess: (data) => queryClient.setQueryData(fitKey, data),
    // A failed check counts too.
    onSettled: () => queryClient.invalidateQueries({ queryKey: ["assistantUsage", user?.id] }),
  });
  // Not check.isPending, which forgets a running check if you leave the page and come back.
  const checking = useIsMutating({ mutationKey: checkKey }) > 0;
  const failure = (check.error as ApiError | null)?.response;
  const outOfMessages = failure?.data?.code === "MONTHLY_LIMIT";
  const { data: billing } = useQuery({
    queryKey: ["billing", user?.id],
    queryFn: () => billingApi.get().then((res) => res.data),
    enabled: outOfMessages,
  });

  if (fit.isError || resume.isError) {
    return (
      <p role="alert" className="text-sm text-red-800">
        Couldn't load your resume match. Reload the page to try again.
      </p>
    );
  }
  if (!fit.data || resume.data === undefined) return <p className="text-sm text-neutral-600">Loading…</p>;

  const { jobDescription, result, outdated } = fit.data;
  const ready = Boolean(jobDescription && resume.data);
  return (
    <div className="space-y-6">
      <div className="grid gap-6 lg:grid-cols-2">
        <PastedText
          label="Your resume"
          hint="Paste the text. It's used for every application."
          saved={resume.data}
          locked={checking}
          onSave={(text) => resumeApi.save(text).then(refresh)}
          onDelete={() => resumeApi.delete().then(refresh)}
        />
        <PastedText
          label="Job description"
          hint="Paste it from the job posting."
          saved={jobDescription}
          locked={checking}
          onSave={(text) => fitApi.saveJobDescription(applicationId, text).then(refresh)}
        />
      </div>

      <div>
        <button
          type="button"
          className="btn-primary"
          disabled={!ready || checking}
          onClick={() => check.mutate()}
        >
          {checking ? "Checking…" : result ? "Check again" : "Check my fit"}
        </button>
        <p role="status" className="mt-2 text-sm text-neutral-600">
          {checking
            ? "This usually takes less than a minute. You can save changes once it's done."
            : ready
            ? "Uses 1 assistant message. Your resume and this job description are sent to Google's Gemini."
            : "Save your resume and the job description first."}
        </p>
        {check.isError && (
          <p role="alert" className="mt-2 text-sm text-red-800">
            {(failure?.status === 429 && failure.data?.error) ||
              ((failure?.status === 400 || failure?.status === 503) && failure.data?.message) ||
              "Couldn't check your fit. Please try again."}{" "}
            {outOfMessages && billing?.canUpgrade && (
              <Link to="/settings?tab=plan" className="font-semibold underline">
                Upgrade to Pro
              </Link>
            )}
          </p>
        )}
      </div>

      {result && (
        <div aria-live="polite">
          {outdated && (
            <p className="mb-4 rounded-lg border border-yellow-300 bg-yellow-50 p-3 text-sm text-yellow-900">
              Your resume has changed since this check. Check again to update it.
            </p>
          )}
          <Result fit={result} />
        </div>
      )}
    </div>
  );
}

function Result({ fit }: { fit: Fit }) {
  return (
    <div className="space-y-5 border-t border-neutral-200 pt-6 text-sm leading-6 text-neutral-800">
      <p className="text-base font-medium leading-7 text-neutral-950">{fit.summary}</p>
      <Section title="What matches" icon={CheckCircle2} tone="border-green-200 bg-green-50 text-green-900" items={fit.matches}>
        {(match) => (
          <>
            <span className="font-semibold">{match.requirement}</span>
            <span className="block text-neutral-700">{match.reason}</span>
            <details className="mt-1 text-neutral-600">
              <summary className="w-fit cursor-pointer font-medium text-neutral-700 hover:text-neutral-950">
                Show {match.evidence.length === 1 ? "1 line" : `${match.evidence.length} lines`} from your resume
              </summary>
              <ul className="mt-1 list-disc space-y-1 pl-5">
                {match.evidence.map((line) => (
                  <li key={line}>{line}</li>
                ))}
              </ul>
            </details>
          </>
        )}
      </Section>
      <Section
        title="Couldn't confirm"
        hint="You may have these, but your resume doesn't clearly show them."
        icon={HelpCircle}
        tone="border-yellow-300 bg-yellow-50 text-yellow-900"
        items={fit.unconfirmed}
      >
        {({ requirement, reason }) => (
          <>
            <span className="font-semibold">{requirement}</span>
            <span className="block text-neutral-700">{reason}</span>
          </>
        )}
      </Section>
      <Section title="Not on your resume" icon={XCircle} tone="border-red-200 bg-red-50 text-red-900" items={fit.gaps}>
        {(gap) => gap}
      </Section>
      <Section
        title="Nice to have, not on your resume"
        icon={CircleDashed}
        tone="border-neutral-300 bg-neutral-100 text-neutral-900"
        items={fit.optionalGaps}
      >
        {(gap) => gap}
      </Section>
      <Section
        title="Lines to reword"
        hint="Make sure each one is still true before you use it."
        icon={PencilLine}
        tone="border-brand-200 bg-brand-50 text-brand-900"
        items={fit.rewrites}
      >
        {(rewrite) => (
          <>
            <p className="text-neutral-600">Now: {rewrite.original}</p>
            <p className="mt-1 font-semibold">Try: {rewrite.suggestion}</p>
            <p className="mt-1 text-neutral-600">{rewrite.reason}</p>
          </>
        )}
      </Section>
    </div>
  );
}

function Section<T>({
  title,
  hint,
  icon: Icon,
  tone,
  items,
  children,
}: {
  title: string;
  hint?: string;
  icon: LucideIcon;
  tone: string;
  items: T[];
  children: (item: T) => ReactNode;
}) {
  if (items.length === 0) return null;
  return (
    <section aria-label={title} className={`overflow-hidden rounded-lg border ${tone}`}>
      <div className="px-4 py-3">
        <div className="flex items-center gap-2">
          <Icon className="h-5 w-5 shrink-0" aria-hidden="true" />
          <h3 className="text-base font-semibold">{title}</h3>
          <span className="ml-auto font-semibold tabular-nums">{items.length}</span>
        </div>
        {hint && <p className="mt-1">{hint}</p>}
      </div>
      <ul className="divide-y divide-neutral-200 bg-white text-neutral-800">
        {items.map((item, index) => (
          <li key={index} className="px-4 py-3">
            {children(item)}
          </li>
        ))}
      </ul>
    </section>
  );
}

function PastedText({
  label,
  hint,
  saved,
  locked,
  onSave,
  onDelete,
}: {
  label: string;
  hint: string;
  saved: string;
  /** While a check runs, since a change would throw its result away and still use a message. */
  locked: boolean;
  onSave: (text: string) => Promise<unknown>;
  onDelete?: () => Promise<unknown>;
}) {
  // null while not editing.
  const [draft, setDraft] = useState<string | null>(null);
  const [showAll, setShowAll] = useState(false);
  const save = useMutation({ mutationFn: onSave, onSuccess: () => setDraft(null) });
  const [confirming, setConfirming] = useState(false);
  const remove = useMutation({
    mutationFn: () => onDelete!(),
    onSuccess: () => setDraft(null),
    onSettled: () => setConfirming(false),
  });
  const busy = save.isPending || remove.isPending;
  const cannotSave = busy || locked;
  // For example that a check is running in another tab.
  const refused = ((save.error ?? remove.error) as ApiError | null)?.response;

  if (saved && draft === null) {
    return (
      <section aria-label={label}>
        <div className="flex items-center justify-between gap-3">
          <h3 className="text-sm font-semibold text-neutral-800">{label}</h3>
          <button type="button" className="btn-ghost" aria-label={`Edit: ${label}`} onClick={() => setDraft(saved)}>
            Edit
          </button>
        </div>
        <p className={`whitespace-pre-line break-words text-sm leading-6 text-neutral-600 ${showAll ? "" : "line-clamp-4"}`}>
          {saved}
        </p>
        {/* Roughly when four lines aren't enough. */}
        {(saved.length > 200 || saved.split("\n").length > 4) && (
          <button
            type="button"
            className="btn-ghost -ml-4"
            aria-expanded={showAll}
            aria-label={`${showAll ? "Show less" : "Show all"}: ${label}`}
            onClick={() => setShowAll(!showAll)}
          >
            {showAll ? "Show less" : "Show all"}
          </button>
        )}
      </section>
    );
  }
  return (
    <section aria-label={label}>
      <label className="block text-sm font-semibold text-neutral-800">
        {label}
        <textarea
          className="field mt-1 font-normal leading-6"
          rows={10}
          placeholder={hint}
          value={draft ?? ""}
          onChange={(event) => setDraft(event.target.value)}
        />
      </label>
      <TextLimit text={draft ?? ""} />
      <div className="mt-2 flex flex-wrap gap-2">
        <button
          type="button"
          className="btn-secondary"
          disabled={!draft?.trim() || draft.length > TEXT_LIMIT || cannotSave}
          onClick={() => {
            remove.reset();
            save.mutate(draft!);
          }}
        >
          Save
        </button>
        {saved && (
          <button type="button" className="btn-ghost" disabled={busy} onClick={() => setDraft(null)}>
            Cancel
          </button>
        )}
        {saved && onDelete && (
          <button type="button" className="btn-ghost" disabled={cannotSave} onClick={() => setConfirming(true)}>
            Delete
          </button>
        )}
      </div>
      {(save.isError || remove.isError) && (
        <p role="alert" className="mt-2 text-sm text-red-800">
          Couldn't {remove.isError ? "delete" : "save"} that.{" "}
          {(refused?.status === 400 && refused.data?.message) || "Please try again."}
        </p>
      )}
      <ConfirmDeleteModal
        isOpen={confirming}
        onClose={() => setConfirming(false)}
        onConfirm={() => {
          save.reset();
          remove.mutate();
        }}
        loading={remove.isPending}
        title="Delete your resume"
        message="This also deletes the resume match results of all your applications. This action cannot be undone."
      />
    </section>
  );
}
