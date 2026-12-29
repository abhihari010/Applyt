import { useState } from "react";
import { useNavigate } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import {
  Upload,
  FileText,
  AlertCircle,
  CheckCircle,
  X,
} from "lucide-react";
import api from "../api";
import { AppShell, PageHeader } from "../components/AppShell";

type RowMessage = {
  rowNumber: number;
  message: string;
  /** Only the company or role is missing, so it can be typed in. */
  fixable?: boolean;
  company?: string | null;
  role?: string | null;
};

interface ImportResult {
  successCount: number;
  errorCount: number;
  skippedCount: number;
  totalProcessed: number;
  errors: RowMessage[];
  warnings: RowMessage[];
}

interface Preview {
  sheets: string[];
  sheet: number;
  rowCount: number;
  columns: { name: string; field: string; samples: string[] }[];
}

const fields = [
  ["COMPANY", "Company"],
  ["ROLE", "Role"],
  ["LOCATION", "Location"],
  ["STATUS", "Status"],
  ["DATE_APPLIED", "Date applied"],
  ["PRIORITY", "Priority"],
  ["JOB_URL", "Job link"],
  ["JOB_DESCRIPTION", "Job description"],
  ["NOTE", "Keep as a note"],
  ["SKIP", "Don't import"],
];

const rowCount = (count: number) => `${count} ${count === 1 ? "row" : "rows"}`;

const RowMessages = ({
  title,
  messages,
  className,
}: {
  title: string;
  messages: RowMessage[];
  className: string;
}) => (
  <div className="surface p-6">
    <h3 className="mb-3 text-lg font-semibold text-neutral-950">
      {title} ({messages.length})
    </h3>
    <div className="max-h-64 space-y-2 overflow-y-auto">
      {messages.map((item, idx) => (
        <div key={idx} className={`rounded border p-3 text-sm ${className}`}>
          {item.rowNumber > 0 && (
            <span className="font-semibold">Row {item.rowNumber}: </span>
          )}
          {item.message}
        </div>
      ))}
    </div>
  </div>
);

type Fixes = Record<number, { company?: string; role?: string }>;

const FixRows = ({
  rows,
  busy,
  onSave,
}: {
  rows: RowMessage[];
  busy: boolean;
  onSave: (fixes: Fixes) => void;
}) => {
  const [fixes, setFixes] = useState<Fixes>({});
  const ready = rows.filter((row) =>
    (["company", "role"] as const).every(
      (field) => row[field] || fixes[row.rowNumber]?.[field]?.trim(),
    ),
  );
  return (
    <form
      className="surface p-6"
      onSubmit={(e) => {
        e.preventDefault();
        onSave(
          Object.fromEntries(
            ready.map(({ rowNumber }) => [rowNumber, fixes[rowNumber]]),
          ),
        );
      }}
    >
      <h3 className="text-lg font-semibold text-neutral-950">
        Fill in what's missing ({rows.length})
      </h3>
      <p className="mt-1 text-sm text-neutral-600">
        These rows need a company and a role. Leave out any you don't want.
      </p>
      <div className="mt-2 max-h-96 divide-y divide-neutral-200 overflow-y-auto">
        {rows.map((row) => (
          <div
            key={row.rowNumber}
            className="grid gap-2 px-1 py-3 text-sm sm:grid-cols-[5rem_1fr_1fr] sm:items-center"
          >
            <span className="font-semibold">Row {row.rowNumber}</span>
            {(["company", "role"] as const).map((field) =>
              row[field] ? (
                <span key={field} className="break-words">
                  {row[field]}
                </span>
              ) : (
                <input
                  key={field}
                  aria-label={`Row ${row.rowNumber} ${field}`}
                  placeholder={field === "company" ? "Company" : "Role"}
                  maxLength={255}
                  disabled={busy}
                  value={fixes[row.rowNumber]?.[field] ?? ""}
                  onChange={(e) =>
                    setFixes({
                      ...fixes,
                      [row.rowNumber]: {
                        ...fixes[row.rowNumber],
                        [field]: e.target.value,
                      },
                    })
                  }
                  className="field"
                />
              ),
            )}
          </div>
        ))}
      </div>
      <button
        type="submit"
        disabled={busy || ready.length === 0}
        className="btn-primary mt-3 w-full"
      >
        {busy ? "Importing..." : `Import ${rowCount(ready.length)}`}
      </button>
    </form>
  );
};

export default function ImportApplications() {
  const [file, setFile] = useState<File | null>(null);
  const [preview, setPreview] = useState<Preview | null>(null);
  const [mapping, setMapping] = useState<string[]>([]);
  const [busy, setBusy] = useState<"reading" | "importing" | null>(null);
  const [result, setResult] = useState<ImportResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const navigate = useNavigate();
  const qc = useQueryClient();

  const upload = (path: string, upload: File, extra: Record<string, string>) => {
    const formData = new FormData();
    formData.append("file", upload);
    Object.entries(extra).forEach(([name, value]) => formData.append(name, value));
    return api.post(`/applications/import/${path}`, formData, {
      headers: { "Content-Type": "multipart/form-data" },
    });
  };

  const clear = () => {
    setFile(null);
    setPreview(null);
    setError(null);
    setResult(null);
  };

  const readFile = async (selected: File, sheet?: number) => {
    setPreview(null);
    setResult(null);
    setError(null);
    if (!/\.(csv|tsv|txt|xlsx|xls)$/i.test(selected.name)) {
      setFile(null);
      setError("Please select a CSV or Excel file");
      return;
    }
    if (selected.size > 5 * 1024 * 1024) {
      setFile(null);
      setError("File size must be less than 5MB");
      return;
    }
    setFile(selected);
    setBusy("reading");
    try {
      const { data } = await upload(
        "preview",
        selected,
        sheet === undefined ? {} : { sheet: String(sheet) },
      );
      setPreview(data);
      setMapping(data.columns.map((column: Preview["columns"][0]) => column.field));
    } catch (err: any) {
      setFile(null);
      setError(
        err.response?.data?.error ?? "We couldn't read this file. Please try again.",
      );
    } finally {
      setBusy(null);
    }
  };

  /** Imports the file, or only the rows in fixes, which are then added to the results on screen. */
  const handleImport = async (fixes?: Fixes) => {
    if (!file || !preview) return;
    setBusy("importing");
    setError(null);
    const show = (next: ImportResult) => {
      if (!fixes || !result) return setResult(next);
      const errors = result.errors
        .filter((row) => !(row.rowNumber in fixes))
        .concat(next.errors);
      setResult({
        successCount: result.successCount + next.successCount,
        skippedCount: result.skippedCount + next.skippedCount,
        errorCount: errors.length,
        totalProcessed: result.totalProcessed,
        errors,
        warnings: result.warnings.concat(next.warnings),
      });
    };
    try {
      const response = await upload("csv", file, {
        sheet: String(preview.sheet),
        fields: mapping.join(","),
        ...(fixes && { fixes: JSON.stringify(fixes) }),
      });
      show(response.data);
    } catch (err: any) {
      if (err.response?.data?.errors) {
        show(err.response.data);
      } else {
        setError(
          err.response?.data?.error ?? "Failed to import. Please try again.",
        );
      }
    } finally {
      setBusy(null);
      qc.invalidateQueries({ queryKey: ["apps"] });
      qc.invalidateQueries({ queryKey: ["applications"] });
    }
  };

  const fixable = result?.errors.filter((row) => row.fixable) ?? [];
  const otherErrors = result?.errors.filter((row) => !row.fixable) ?? [];
  const missing = ["COMPANY", "ROLE"].filter((field) => !mapping.includes(field));

  return (
    <AppShell maxWidth="4xl">
        <PageHeader
          eyebrow="Bulk capture"
          title="Import Applications"
          description="Upload a spreadsheet to bring your existing search history into the cockpit."
        />

        {/* Instructions Card */}
        <div className="surface mb-6 p-6">
          <h2 className="mb-3 flex items-center text-lg font-semibold text-neutral-950">
            <FileText className="w-5 h-5 mr-2" />
            Use the spreadsheet you already have
          </h2>
          <ul className="list-inside list-disc space-y-1 text-sm text-neutral-700">
            <li>
              It needs a <strong>company</strong> and a <strong>role</strong>{" "}
              for each row. Everything else is optional.
            </li>
            <li>
              Column names don't have to match ours. You'll check where each one
              goes before anything is saved.
            </li>
            <li>
              Columns we don't have a place for, like salary or recruiter, are
              kept as notes on each application.
            </li>
            <li>
              Applications you already have are skipped, so you can upload the
              same file again.
            </li>
          </ul>
        </div>

        {/* Upload Section */}
        <div className="surface mb-6 p-6">
          <h2 className="text-xl font-semibold mb-4">Upload your file</h2>

          <div className="space-y-4">
            <div>
              <label
                htmlFor="csv-upload"
                onDragOver={(e) => e.preventDefault()}
                onDrop={(e) => {
                  e.preventDefault();
                  if (!busy && e.dataTransfer.files[0]) readFile(e.dataTransfer.files[0]);
                }}
                className="flex h-36 w-full cursor-pointer flex-col items-center justify-center rounded-lg border-2 border-dashed border-neutral-300 bg-neutral-50/60 transition-colors focus-within:border-brand-600 focus-within:ring-2 focus-within:ring-brand-600/20 hover:border-brand-500 hover:bg-brand-50"
              >
                <div className="flex flex-col items-center justify-center pt-5 pb-6">
                  <Upload className="mb-2 h-10 w-10 text-brand-700" />
                  <p className="text-sm text-neutral-600">
                    {file ? (
                        <span className="font-semibold text-brand-700">
                        {file.name}
                      </span>
                    ) : (
                      <>
                        <span className="font-semibold">Click to upload</span>{" "}
                        or drag and drop
                      </>
                    )}
                  </p>
                  <p className="mt-1 text-xs text-neutral-500">
                    CSV or Excel (.xlsx), up to 5MB
                  </p>
                </div>
                <input
                  id="csv-upload"
                  type="file"
                  accept=".csv,.tsv,.txt,.xlsx"
                  disabled={busy !== null}
                  onChange={(e) => {
                    if (e.target.files?.[0]) readFile(e.target.files[0]);
                    e.target.value = ""; // So choosing the same file again, once it's fixed, counts
                  }}
                  className="sr-only"
                />
              </label>
            </div>

            {file && (
              <div className="flex items-center justify-between rounded-lg border border-neutral-200 bg-neutral-50 p-3">
                <div className="flex items-center">
                  <FileText className="w-5 h-5 text-brand-700 mr-2" />
                  <span className="text-sm font-medium">{file.name}</span>
                  <span className="text-xs text-gray-500 ml-2">
                    ({(file.size / 1024).toFixed(1)} KB)
                  </span>
                </div>
                <button
                  onClick={clear}
                  disabled={busy !== null}
                  aria-label="Remove file"
                  className="icon-button text-neutral-500 hover:text-red-700"
                >
                  <X className="w-5 h-5" />
                </button>
              </div>
            )}

            {busy === "reading" && (
              <p role="status" className="text-sm text-neutral-600">
                Reading your file...
              </p>
            )}

            {preview && !result && (
              <>
                {preview.sheets.length > 1 && (
                  <label className="block text-sm font-semibold text-neutral-700">
                    Sheet
                    <select
                      value={preview.sheet}
                      disabled={busy !== null}
                      onChange={(e) => file && readFile(file, Number(e.target.value))}
                      className="field mt-1"
                    >
                      {preview.sheets.map((name, index) => (
                        <option key={index} value={index}>
                          {name}
                        </option>
                      ))}
                    </select>
                  </label>
                )}

                <div>
                  <h3 className="font-semibold text-neutral-950">
                    Check where each column goes
                  </h3>
                  <ul className="mt-2 divide-y divide-neutral-200">
                    {preview.columns.map((column, index) => (
                      <li
                        key={index}
                        className="flex flex-col gap-2 py-3 sm:flex-row sm:items-center sm:justify-between"
                      >
                        <div className="min-w-0">
                          <p className="break-words text-sm font-medium text-neutral-900">
                            {column.name}
                          </p>
                          <p className="truncate text-xs text-neutral-500">
                            {column.samples.join(" · ") || "Empty"}
                          </p>
                        </div>
                        <select
                          aria-label={`Where ${column.name} goes`}
                          value={mapping[index]}
                          disabled={busy !== null}
                          onChange={(e) =>
                            setMapping(
                              mapping.map((field, i) =>
                                i === index ? e.target.value : field,
                              ),
                            )
                          }
                          className="field sm:w-52 sm:shrink-0"
                        >
                          {fields.map(([value, label]) => (
                            <option key={value} value={value}>
                              {label}
                            </option>
                          ))}
                        </select>
                      </li>
                    ))}
                  </ul>
                </div>

                {missing.length > 0 && (
                  <p className="text-sm text-red-700">
                    Choose which column has the{" "}
                    {missing.map((field) => field.toLowerCase()).join(" and the ")}.
                  </p>
                )}
                <button
                  onClick={() => handleImport()}
                  disabled={busy !== null || missing.length > 0 || preview.rowCount === 0}
                  className="btn-primary w-full"
                >
                  {busy === "importing"
                    ? "Importing..."
                    : `Import ${rowCount(preview.rowCount)}`}
                </button>
              </>
            )}
          </div>
        </div>

        {/* Error Message */}
        {error && (
          <div className="mb-6 rounded-lg border border-red-200 bg-red-50 p-4">
            <div className="flex items-start">
              <AlertCircle className="w-5 h-5 text-red-600 mr-2 mt-0.5" />
              <div>
                <h3 className="font-semibold text-red-900">Import Failed</h3>
                <p className="text-sm text-red-700 mt-1">{error}</p>
              </div>
            </div>
          </div>
        )}

        {/* Results */}
        {result && (
          <div className="space-y-4">
            {/* Summary */}
            <div className="surface p-6">
              <h2 className="text-xl font-semibold mb-4 flex items-center">
                <CheckCircle className="w-6 h-6 text-green-600 mr-2" />
                Import Summary
              </h2>
              <div className="grid grid-cols-1 gap-4 sm:grid-cols-4">
                <div className="text-center">
                  <div className="metric-value text-green-700">
                    {result.successCount}
                  </div>
                  <div className="text-sm text-gray-600">Successful</div>
                </div>
                <div className="text-center">
                  <div className="metric-value text-neutral-700">
                    {result.skippedCount}
                  </div>
                  <div className="text-sm text-gray-600">Already had</div>
                </div>
                <div className="text-center">
                  <div className="metric-value text-red-700">
                    {result.errorCount}
                  </div>
                  <div className="text-sm text-gray-600">Failed</div>
                </div>
                <div className="text-center">
                  <div className="metric-value text-brand-700">
                    {result.totalProcessed}
                  </div>
                  <div className="text-sm text-gray-600">Total Rows</div>
                </div>
              </div>

              {result.successCount > 0 && (
                <button
                  onClick={() => navigate("/applications")}
                  className="btn-primary mt-4 w-full"
                >
                  View Applications
                </button>
              )}
            </div>

            {fixable.length > 0 && (
              <FixRows
                rows={fixable}
                busy={busy !== null}
                onSave={handleImport}
              />
            )}
            {otherErrors.length > 0 && (
              <RowMessages
                title="Not imported"
                messages={otherErrors}
                className="border-red-200 bg-red-50 text-red-900"
              />
            )}
            {result.warnings.length > 0 && (
              <RowMessages
                title="Imported, but check these"
                messages={result.warnings}
                className="border-yellow-200 bg-yellow-50 text-yellow-900"
              />
            )}
          </div>
        )}
    </AppShell>
  );
}
