import { useQuery } from "@tanstack/react-query";
import { prepApi, resumeApi } from "../../api";
import { useAuth } from "../../hooks/useAuth";
import GeminiCheck from "./GeminiCheck";

export default function PrepTab({ applicationId, onOpenFit }: { applicationId: string; onOpenFit: () => void }) {
  const { user } = useAuth();
  const prep = useQuery({
    queryKey: ["prep", applicationId],
    queryFn: () => prepApi.get(applicationId).then((res) => res.data),
  });
  const resume = useQuery({
    queryKey: ["resume", user?.id],
    queryFn: () => resumeApi.get().then((res) => res.data.content),
  });

  if (prep.isError || resume.isError) {
    return (
      <p role="alert" className="text-sm text-red-800">
        Couldn't load your interview prep. Reload the page to try again.
      </p>
    );
  }
  if (!prep.data || resume.data === undefined) return <p className="text-sm text-neutral-600">Loading…</p>;

  const { jobDescription, result, outdated } = prep.data;
  const ready = Boolean(jobDescription && resume.data);
  return (
    <div className="space-y-6">
      <p className="max-w-2xl text-sm leading-6 text-neutral-700">
        Get questions this job is likely to bring up, with the parts of your resume you can answer them with.
      </p>
      <div>
        <GeminiCheck
          applicationId={applicationId}
          kind="prep"
          run={() => prepApi.write(applicationId)}
          ready={ready}
          label={result ? "Write new questions" : "Prepare me"}
          running="Preparing…"
          notReady="This needs your resume and the job description."
          failed="Couldn't prepare your questions. Please try again."
        />
        {!ready && (
          <button type="button" className="btn-secondary mt-3" onClick={onOpenFit}>
            Add them in Resume match
          </button>
        )}
      </div>

      {result && (
        <div aria-live="polite" className="border-t border-neutral-200 pt-6">
          {outdated && (
            <p className="mb-4 rounded-lg border border-yellow-300 bg-yellow-50 p-3 text-sm text-yellow-900">
              Your resume has changed since these were written. Write new questions to update them.
            </p>
          )}
          <h3 className="text-base font-semibold text-neutral-950">Questions to practice</h3>
          <p className="mt-1 text-sm text-neutral-600">
            These are Gemini's guesses, so expect others too. Only say what's true for you.
          </p>
          <ol className="mt-4 divide-y divide-neutral-200 rounded-lg border border-neutral-200 text-sm leading-6 text-neutral-800">
            {result.questions.map(({ question, why, story, tip }, index) => (
              <li key={index} className="p-4">
                <p className="text-base font-semibold text-neutral-950">
                  {index + 1}. {question}
                </p>
                <p className="mt-1 text-neutral-600">{why}</p>
                {story.length > 0 ? (
                  <>
                    <p className="mt-3 font-semibold">From your resume</p>
                    <ul className="list-disc space-y-1 pl-5">
                      {story.map((line) => (
                        <li key={line}>{line}</li>
                      ))}
                    </ul>
                  </>
                ) : (
                  <p className="mt-3 font-semibold">We didn't find a story for this on your resume</p>
                )}
                <p className="mt-3">
                  <span className="font-semibold">Tip:</span> {tip}
                </p>
              </li>
            ))}
          </ol>
        </div>
      )}
    </div>
  );
}
