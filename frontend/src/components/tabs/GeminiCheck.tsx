import { useIsMutating, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Link } from "react-router-dom";
import { billingApi, JobCheck } from "../../api";
import { useAuth } from "../../hooks/useAuth";

type ApiError = { response?: { status?: number; data?: { error?: string; message?: string; code?: string } } };

/** Whether Gemini is working on this application. The server does one thing at a time for each. */
export const useGeminiBusy = (applicationId: string) =>
  useIsMutating({ mutationKey: ["geminiCheck", applicationId] }) > 0;

/** The button that uses a message, and how it went. Its answer goes in the [kind, applicationId] query. */
export default function GeminiCheck<T>({
  applicationId,
  kind,
  run,
  ready,
  label,
  running,
  notReady,
  failed,
}: {
  applicationId: string;
  kind: "fit" | "prep";
  run: () => Promise<{ data: JobCheck<T> }>;
  ready: boolean;
  label: string;
  running: string;
  notReady: string;
  failed: string;
}) {
  const { user } = useAuth();
  const queryClient = useQueryClient();
  const mutationKey = ["geminiCheck", applicationId, kind];
  const check = useMutation({
    mutationKey,
    mutationFn: () => run().then((res) => res.data),
    onSuccess: (data) => queryClient.setQueryData([kind, applicationId], data),
    // A failed check counts too.
    onSettled: () => queryClient.invalidateQueries({ queryKey: ["assistantUsage", user?.id] }),
  });
  // Not check.isPending, which forgets a running check if you leave the page and come back.
  const checking = useIsMutating({ mutationKey }) > 0;
  const busy = useGeminiBusy(applicationId);
  const failure = (check.error as ApiError | null)?.response;
  const outOfMessages = failure?.data?.code === "MONTHLY_LIMIT";
  const { data: billing } = useQuery({
    queryKey: ["billing", user?.id],
    queryFn: () => billingApi.get().then((res) => res.data),
    enabled: outOfMessages,
  });

  return (
    <div>
      <button type="button" className="btn-primary" disabled={!ready || busy} onClick={() => check.mutate()}>
        {checking ? running : label}
      </button>
      <p role="status" className="mt-2 text-sm text-neutral-600">
        {checking
          ? "This usually takes less than a minute. You can save changes to your resume once it's done."
          : busy
          ? "Gemini is still working on this application. You can start this once it's done."
          : ready
          ? "Uses 1 assistant message. Your resume and this job description are sent to Google's Gemini."
          : notReady}
      </p>
      {check.isError && (
        <p role="alert" className="mt-2 text-sm text-red-800">
          {(failure?.status === 429 && failure.data?.error) ||
            ((failure?.status === 400 || failure?.status === 503) && failure.data?.message) ||
            failed}{" "}
          {outOfMessages && billing?.canUpgrade && (
            <Link to="/settings?tab=plan" className="font-semibold underline">
              Upgrade to Pro
            </Link>
          )}
        </p>
      )}
    </div>
  );
}
