import React, { useEffect, useState } from "react";
import { useNavigate } from "react-router-dom";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import apiClient, { OpenJob } from "../api";
import { applicationDraft } from "../applicationDraft";
import { useAuth } from "../hooks/useAuth";
import DatePicker from "react-datepicker";
import { dayFromIso, dayToIso } from "../dates";
import "react-datepicker/dist/react-datepicker.css";
import ImportJobModal, {
  ImportedData,
  ConfidenceBadge,
} from "../components/ImportJobModal";
import { Link as LinkIcon, AlertCircle } from "lucide-react";
import { useLocation } from "react-router-dom";
import { AppShell, PageHeader } from "../components/AppShell";
import TextLimit, { TEXT_LIMIT } from "../components/TextLimit";
type FormState = {
  company: string;
  role: string;
  location?: string;
  jobUrl?: string;
  dateApplied?: string;
  priority?: "LOW" | "MEDIUM" | "HIGH";
  status?: string;
  jobDescription?: string;
};

type Filled = Pick<FormState, "location" | "jobUrl" | "jobDescription"> & {
  company?: string;
  role?: string;
};

type Draft = {
  form: FormState;
  filled: Filled;
  importedData: ImportedData | null;
  /** The Open Jobs link it started from, if any. */
  startedFrom?: string;
};

const BLANK: FormState = {
  company: "",
  role: "",
  priority: "MEDIUM",
  status: "SAVED",
};

const same = (a?: string, b?: string) =>
  a?.trim().toLowerCase() === b?.trim().toLowerCase();

// Importing again can add to the same job, like pasting the text of a link we couldn't read.
function isSameJob(before: Filled, now: Filled) {
  if (!before.role) return true;
  return (
    same(before.role, now.role) &&
    (!before.company || !now.company || same(before.company, now.company))
  );
}

export default function NewApplication() {
  const { user } = useAuth();
  const userId = user?.id;
  const location = useLocation();
  const job = location.state?.prefillJob as OpenJob | undefined;
  // Picking a job in Open Jobs starts with that job, unless the draft is already for it.
  const [draft, setDraft] = useState<Draft | null>(() => {
    const saved = userId ? applicationDraft.load<Draft>(userId) : null;
    return job && saved?.startedFrom !== job.jobUrl ? null : saved;
  });
  // What we filled in, as opposed to what the user typed.
  const [filled, setFilled] = useState<Filled>(
    () =>
      draft?.filled ??
      (job
        ? {
            company: job.company,
            role: job.role,
            location: job.location,
            jobUrl: job.jobUrl,
          }
        : {}),
  );
  const [form, setForm] = useState<FormState>(
    () => draft?.form ?? { ...BLANK, ...filled },
  );
  const [errors, setErrors] = useState<{ [key: string]: string }>({});
  const [isImportModalOpen, setIsImportModalOpen] = useState(false);
  const [importedData, setImportedData] = useState<ImportedData | null>(
    draft?.importedData ?? null,
  );
  const navigate = useNavigate();
  const qc = useQueryClient();

  const startedFrom = job?.jobUrl ?? draft?.startedFrom;
  useEffect(() => {
    if (!userId) return;
    const started = [form.company, form.role, form.location, form.jobUrl, form.jobDescription, form.dateApplied];
    if (started.some((value) => value?.trim())) {
      applicationDraft.save(userId, { form, filled, importedData, startedFrom } satisfies Draft);
    } else {
      applicationDraft.clear(userId);
    }
  }, [userId, form, filled, importedData, startedFrom]);

  const startOver = () => {
    setForm(BLANK);
    setFilled({});
    setImportedData(null);
    setErrors({});
    setDraft(null);
    setLoadingDescription(false);
    navigate("/applications/new", { replace: true }); // Forgets the Open Jobs job
  };

  // Open Jobs doesn't come with descriptions, so read it from the job's own page.
  const [loadingDescription, setLoadingDescription] = useState(false);
  useEffect(() => {
    if (!job || draft?.form.jobDescription) return;
    let current = true;
    setLoadingDescription(true);
    apiClient
      .post<ImportedData>("/apps/import", {
        externalSource: job.jobUrl,
        descriptionOnly: true,
      })
      .then(({ data }) => {
        if (!current) return;
        const jobUrl = data.confidence >= 90 ? data.jobUrl : job.jobUrl;
        setForm((form) => ({
          ...form,
          // Never over something typed while this was loading.
          jobDescription: form.jobDescription || data.description || "",
          jobUrl: form.jobUrl === job.jobUrl ? jobUrl : form.jobUrl,
        }));
        setFilled((filled) =>
          filled.jobUrl === job.jobUrl
            ? { ...filled, jobUrl, jobDescription: data.description }
            : filled,
        );
      })
      .catch(() => {}) // It's optional, and the user can still paste it in.
      .finally(() => current && setLoadingDescription(false));
    return () => {
      current = false;
    };
  }, [job]);

  const createMut = useMutation<any, Error, FormState>({
    mutationFn: async (payload: FormState) => {
      const res = await apiClient.post("/apps", payload);
      return res.data;
    },
    onSuccess: (created) => {
      if (userId) applicationDraft.clear(userId);
      qc.invalidateQueries({ queryKey: ["apps"] });
      qc.invalidateQueries({ queryKey: ["applications"] });
      navigate(created?.id ? `/applications/${created.id}` : "/applications");
    },
    onError: (error: any) => {
      setErrors(
        error.response?.data?.errors ?? {
          form: error.response?.data?.message || "Error creating application",
        },
      );
    },
  });

  const submit = (e: React.FormEvent) => {
    e.preventDefault();

    // Validation
    const newErrors: { [key: string]: string } = {};
    if (!form.company || form.company.trim() === "") {
      newErrors.company = "Company is required";
    }
    if (!form.role || form.role.trim() === "") {
      newErrors.role = "Role is required";
    }

    if (Object.keys(newErrors).length > 0) {
      setErrors(newErrors);
      return;
    }

    setErrors({});
    createMut.mutate(form);
  };

  const handleImportSuccess = (data: ImportedData) => {
    const now: Filled = {
      company: data.company,
      role: data.role,
      location: data.location,
      jobUrl: data.jobUrl,
      jobDescription: data.description,
    };
    const sameJob = isSameJob(filled, now);
    // A different job clears what the last one filled in, but never what the user typed.
    const pick = (key: keyof Filled) =>
      now[key] || (!sameJob && form[key] === filled[key] ? "" : form[key]) || "";
    const next = {
      company: pick("company"),
      role: pick("role"),
      location: pick("location"),
      jobUrl: pick("jobUrl"),
      jobDescription: pick("jobDescription"),
    };
    setImportedData(data);
    setForm({ ...form, ...next });
    const kept = (key: keyof Filled) =>
      now[key] || (sameJob ? filled[key] : undefined);
    setFilled({
      company: kept("company"),
      role: kept("role"),
      location: kept("location"),
      jobUrl: kept("jobUrl"),
      jobDescription: kept("jobDescription"),
    });
  };

  return (
    <AppShell maxWidth="4xl">
      <ImportJobModal
        isOpen={isImportModalOpen}
        onClose={() => setIsImportModalOpen(false)}
        onImportSuccess={handleImportSuccess}
      />
      <PageHeader
        eyebrow="Capture"
        title="New Application"
        description="Save the essentials now. You can enrich notes, contacts, reminders, and attachments later."
        actions={
          <button
            type="button"
            onClick={() => setIsImportModalOpen(true)}
            className="btn-secondary"
          >
            <LinkIcon className="w-4 h-4" />
            Import a job
          </button>
        }
      />

      <div className="surface p-5 sm:p-8">
        {draft && (
          <div className="mb-6 flex flex-wrap items-center justify-between gap-3 rounded-lg border border-neutral-200 bg-neutral-50 p-4">
            <p className="text-sm text-neutral-700">
              We kept your unfinished application.
            </p>
            <button type="button" onClick={startOver} className="btn-secondary">
              Start over
            </button>
          </div>
        )}
        {importedData && (
          <div className="mb-6 rounded-lg border border-brand-200 bg-brand-50 p-4">
            <div className="flex items-start justify-between mb-2">
              <div className="flex items-center gap-2">
                <p className="text-sm font-semibold text-brand-900">
                  {importedData.role
                    ? "Filled in from the job posting"
                    : importedData.description
                      ? "We saved the job's text. Type in the details we couldn't find"
                      : "We couldn't read this job. Import it again with the job's text pasted in, or type it here"}
                </p>
                {importedData.role && (
                  <ConfidenceBadge confidence={importedData.confidence} />
                )}
              </div>
            </div>
            {importedData.warnings && importedData.warnings.length > 0 && (
              <div className="mt-2 space-y-1">
                {importedData.warnings.map((warning, idx) => (
                  <div
                    key={idx}
                    className="flex items-start gap-2 text-xs text-yellow-800"
                  >
                    <AlertCircle className="w-3 h-3 shrink-0 mt-0.5" />
                    <span>{warning}</span>
                  </div>
                ))}
              </div>
            )}
            <p className="mt-2 text-xs text-brand-700">
              Review and edit the fields below before saving
            </p>
          </div>
        )}
        <form onSubmit={submit} className="grid gap-4">
          <div>
            <label className="mb-1 block text-sm font-semibold text-neutral-700">
              Company
            </label>
            <input
              value={form.company}
              onChange={(e) => {
                setForm({ ...form, company: e.target.value });
                if (errors.company) setErrors({ ...errors, company: "" });
              }}
              placeholder="Company"
              className={`field ${
                errors.company ? "border-red-500 focus:ring-red-500/20" : ""
              }`}
              required
            />
            {errors.company && (
              <p className="text-red-600 text-sm">{errors.company}</p>
            )}
          </div>

          <div>
            <label className="mb-1 block text-sm font-semibold text-neutral-700">
              Role
            </label>
            <input
              value={form.role}
              onChange={(e) => {
                setForm({ ...form, role: e.target.value });
                if (errors.role) setErrors({ ...errors, role: "" });
              }}
              placeholder="Role"
              className={`field ${
                errors.role ? "border-red-500 focus:ring-red-500/20" : ""
              }`}
              required
            />
            {errors.role && (
              <p className="text-red-600 text-sm">{errors.role}</p>
            )}
          </div>
          <div>
            <label className="mb-1 block text-sm font-semibold text-neutral-700">
              Location
            </label>
            <input
              value={form.location || ""}
              onChange={(e) => setForm({ ...form, location: e.target.value })}
              placeholder="Location"
              className="field"
            />
          </div>
          <div>
            <label className="mb-1 block text-sm font-semibold text-neutral-700">
              Job URL
            </label>
            <input
              value={form.jobUrl || ""}
              onChange={(e) => setForm({ ...form, jobUrl: e.target.value })}
              placeholder="Job URL"
              className="field"
            />
            {errors.jobUrl && (
              <p className="text-red-600 text-sm">{errors.jobUrl}</p>
            )}
          </div>
          <div>
            <label htmlFor="job-description" className="mb-1 block text-sm font-semibold text-neutral-700">
              Job description
            </label>
            <textarea
              id="job-description"
              value={form.jobDescription || ""}
              onChange={(e) => setForm({ ...form, jobDescription: e.target.value })}
              placeholder={
                loadingDescription
                  ? "Getting the description from the job's page..."
                  : "Optional. Used to compare the job to your resume"
              }
              rows={6}
              className="field leading-6"
            />
            <TextLimit text={form.jobDescription || ""} />
          </div>
          <div className="grid gap-4 sm:grid-cols-2">
            <div>
              <label className="mb-1 block text-sm font-semibold text-neutral-700">
                Priority
              </label>
              <select
                value={form.priority}
                onChange={(e) =>
                  setForm({ ...form, priority: e.target.value as any })
                }
                className="field"
              >
                <option value="LOW">Low</option>
                <option value="MEDIUM">Med</option>
                <option value="HIGH">High</option>
              </select>
            </div>
            <div>
              <label className="mb-1 block text-sm font-semibold text-neutral-700">
                Status
              </label>
              <select
                value={form.status}
                onChange={(e) => setForm({ ...form, status: e.target.value })}
                className="field"
              >
                <option value="SAVED">Saved</option>
                <option value="APPLIED">Applied</option>
                <option value="OA">OA</option>
                <option value="INTERVIEW">Interview</option>
                <option value="OFFER">Offer</option>
                <option value="ACCEPTED">Accepted</option>
                <option value="REJECTED">Rejected</option>
              </select>
            </div>
          </div>
          <div>
            <label className="mb-1 block text-sm font-semibold text-neutral-700">
              Date Applied
            </label>
            <DatePicker
              selected={form.dateApplied ? dayFromIso(form.dateApplied) : null}
              onChange={(date: Date | null) => {
                setForm({
                  ...form,
                  dateApplied: date ? dayToIso(date) : undefined,
                });
              }}
              dateFormat="MMM d, yyyy"
              className="field"
              placeholderText="Select date"
              wrapperClassName="w-full"
            />
          </div>
          {errors.form && <p className="text-red-600 text-sm">{errors.form}</p>}
          <div className="flex items-center gap-2 pt-2">
            <button
              type="submit"
              disabled={createMut.isPending || (form.jobDescription ?? "").length > TEXT_LIMIT}
              className="btn-primary"
            >
              {createMut.isPending ? "Creating..." : "Create Application"}
            </button>
          </div>
          {createMut.isError && (
            <div className="mt-2 rounded-lg border border-red-200 bg-red-50 p-3 text-red-700">
              Error creating application
            </div>
          )}
        </form>
      </div>
    </AppShell>
  );
}
