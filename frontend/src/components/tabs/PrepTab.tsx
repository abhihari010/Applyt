import { useQuery } from "@tanstack/react-query";
import { contactsApi, notesApi, prepApi, resumeApi } from "../../api";
import { useAuth } from "../../hooks/useAuth";
import GeminiCheck from "./GeminiCheck";

export default function PrepTab({
  applicationId,
  company,
  role,
  onOpen,
}: {
  applicationId: string;
  company: string;
  role: string;
  onOpen: (tab: "fit" | "notes" | "contacts") => void;
}) {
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
    <div className="grid gap-8 lg:grid-cols-[minmax(0,1fr)_18rem]">
      <div className="space-y-6">
        <p className="max-w-2xl text-sm leading-6 text-neutral-700">
          Get questions this job is likely to bring up, with the parts of your resume you can answer them with.{" "}
          <a
            href={`https://www.google.com/search?q=${encodeURIComponent(`${company} ${role} interview questions`)}`}
            target="_blank"
            rel="noopener noreferrer"
            className="font-semibold underline"
          >
            See what candidates report on Google
          </a>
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
            <button type="button" className="btn-secondary mt-3" onClick={() => onOpen("fit")}>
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
      <NotesAndContacts applicationId={applicationId} onOpen={onOpen} />
    </div>
  );
}

/** What the user already saved about this job, to read next to the questions. */
function NotesAndContacts({
  applicationId,
  onOpen,
}: {
  applicationId: string;
  onOpen: (tab: "notes" | "contacts") => void;
}) {
  // The same keys as the Notes and Contacts tabs, so adding one there shows here.
  const notes = useQuery({
    queryKey: ["notes", applicationId],
    queryFn: () => notesApi.getByApp(applicationId).then((res) => res.data),
  });
  const contacts = useQuery({
    queryKey: ["contacts", applicationId],
    queryFn: () => contactsApi.getByApp(applicationId).then((res) => res.data),
  });

  return (
    <aside className="space-y-6 text-sm leading-6 text-neutral-800">
      <section aria-label="Your contacts">
        <h3 className="text-base font-semibold text-neutral-950">Your contacts</h3>
        {contacts.isError && <p role="alert" className="mt-1 text-red-800">Couldn't load your contacts.</p>}
        {contacts.data?.length === 0 && <p className="mt-1 text-neutral-600">No one saved for this job yet.</p>}
        <ul className="mt-1 space-y-2">
          {contacts.data?.map((contact) => (
            <li key={contact.id} className="break-words">
              <p className="font-semibold">{contact.name}</p>
              {contact.title && <p className="text-neutral-600">{contact.title}</p>}
              {contact.email && <p className="text-neutral-600">{contact.email}</p>}
              {contact.linkedinUrl && (
                <a href={contact.linkedinUrl} target="_blank" rel="noopener noreferrer" className="underline">
                  LinkedIn
                </a>
              )}
            </li>
          ))}
        </ul>
        <button type="button" className="btn-secondary mt-3" onClick={() => onOpen("contacts")}>
          Open contacts
        </button>
      </section>
      <section aria-label="Your notes">
        <h3 className="text-base font-semibold text-neutral-950">Your notes</h3>
        {notes.isError && <p role="alert" className="mt-1 text-red-800">Couldn't load your notes.</p>}
        {notes.data?.length === 0 && <p className="mt-1 text-neutral-600">No notes for this job yet.</p>}
        <ul className="mt-1 divide-y divide-neutral-200">
          {notes.data?.map((note) => (
            <li key={note.id} className="whitespace-pre-wrap break-words py-2">
              {note.content}
            </li>
          ))}
        </ul>
        <button type="button" className="btn-secondary mt-3" onClick={() => onOpen("notes")}>
          Open notes
        </button>
      </section>
    </aside>
  );
}
