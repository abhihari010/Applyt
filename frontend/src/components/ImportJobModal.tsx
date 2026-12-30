import React, { useState } from "react";
import {
  X,
  Link as LinkIcon,
  AlertCircle,
  CheckCircle2,
  AlertTriangle,
} from "lucide-react";
import apiClient from "../api";
import { TEXT_LIMIT } from "./TextLimit";

interface ImportJobModalProps {
  isOpen: boolean;
  onClose: () => void;
  onImportSuccess: (data: ImportedData) => void;
}

export interface ImportedData {
  company: string;
  role: string;
  location?: string;
  jobUrl?: string;
  description?: string;
  confidence: number;
  warnings: string[];
}

export default function ImportJobModal({
  isOpen,
  onClose,
  onImportSuccess,
}: ImportJobModalProps) {
  const [url, setUrl] = useState("");
  const [text, setText] = useState("");
  const [isLoading, setIsLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  if (!isOpen) return null;

  const handleImport = async () => {
    if (!url.trim() && !text.trim()) {
      setError("Please enter a URL or the job's text");
      return;
    }

    setIsLoading(true);
    setError(null);

    try {
      const res = await apiClient.post<ImportedData>("/apps/import", {
        externalSource: url,
        text,
      });
      const data = res.data;

      if (data.warnings?.includes("Invalid or unsafe URL")) {
        setError("That doesn't look like a link to a job. Check it and try again.");
        return;
      }

      // Even if the page couldn't be read, the form keeps the link and says what's missing.
      onImportSuccess(data);
      handleClose();
    } catch (err: any) {
      console.error("Import error:", err);
      if (err.response?.status === 429) {
        setError("That's a lot of imports at once. Wait a minute and try again.");
      } else if (err.response?.data?.message) {
        setError(err.response.data.message);
      } else if (err.message) {
        setError(err.message);
      } else {
        setError(
          "Failed to import job posting. Please try again or enter details manually."
        );
      }
    } finally {
      setIsLoading(false);
    }
  };

  const handleClose = () => {
    setUrl("");
    setText("");
    setError(null);
    onClose();
  };

  return (
    <div className="fixed inset-0 bg-black bg-opacity-50 flex items-center justify-center z-50 p-4">
      <div className="bg-white rounded-lg shadow-xl max-w-md w-full">
        {/* Header */}
        <div className="flex items-center justify-between p-6 border-b border-gray-200">
          <div className="flex items-center gap-2">
            <LinkIcon className="w-5 h-5 text-blue-600" />
            <h2 className="text-xl font-bold text-gray-900">Import a job</h2>
          </div>
          <button
            onClick={handleClose}
            className="text-gray-400 hover:text-gray-600 transition-colors"
          >
            <X className="w-5 h-5" />
          </button>
        </div>

        {/* Body */}
        <div className="p-6 space-y-4">
          <div>
            <label
              htmlFor="import-url"
              className="block text-sm font-medium text-gray-700 mb-2"
            >
              Job Posting URL
            </label>
            <input
              id="import-url"
              type="url"
              value={url}
              onChange={(e) => setUrl(e.target.value)}
              onKeyDown={(e) => e.key === "Enter" && handleImport()}
              placeholder="https://example.com/jobs/123"
              className="w-full p-3 border border-gray-300 rounded-lg focus:ring-2 focus:ring-blue-500 focus:border-blue-500"
              disabled={isLoading}
              autoFocus
            />
            <p className="mt-2 text-sm text-gray-500">
              Paste a link to a job on Greenhouse, Lever, Ashby, Workday, or a
              company's own site
            </p>
          </div>

          <div>
            <label
              htmlFor="import-text"
              className="block text-sm font-medium text-gray-700 mb-2"
            >
              Or paste the job's text
            </label>
            <textarea
              id="import-text"
              value={text}
              onChange={(e) => setText(e.target.value)}
              rows={5}
              maxLength={TEXT_LIMIT}
              className="w-full p-3 border border-gray-300 rounded-lg focus:ring-2 focus:ring-blue-500 focus:border-blue-500"
              disabled={isLoading}
            />
            <p className="mt-2 text-sm text-gray-500">
              For sites we can't open, like ones that need a login. We'll fill
              in the form from it.
            </p>
          </div>

          {error && (
            <div className="flex items-start gap-2 p-3 bg-red-50 border border-red-200 rounded-lg">
              <AlertCircle className="w-5 h-5 text-red-600 shrink-0 mt-0.5" />
              <p className="text-sm text-red-700">{error}</p>
            </div>
          )}
        </div>

        {/* Footer */}
        <div className="flex items-center justify-end gap-3 p-6 border-t border-gray-200 bg-gray-50 rounded-b-lg">
          <button
            onClick={handleClose}
            disabled={isLoading}
            className="px-4 py-2 text-gray-700 hover:bg-gray-100 rounded-lg transition-colors disabled:opacity-50 cursor-pointer"
          >
            Cancel
          </button>
          <button
            onClick={handleImport}
            disabled={isLoading || (!url.trim() && !text.trim())}
            className="cursor-pointer px-6 py-2 bg-blue-600 text-white rounded-lg font-medium hover:bg-blue-700 transition-colors disabled:bg-gray-400 disabled:cursor-not-allowed flex items-center gap-2"
          >
            {isLoading ? (
              <>
                <div className="w-4 h-4 border-2 border-white border-t-transparent rounded-full animate-spin" />
                Importing...
              </>
            ) : (
              "Import"
            )}
          </button>
        </div>
      </div>
    </div>
  );
}

export function ConfidenceBadge({ confidence }: { confidence: number }) {
  if (confidence >= 80) {
    return (
      <div className="inline-flex items-center gap-1 px-2 py-1 bg-green-100 text-green-800 rounded-full text-xs font-medium">
        <CheckCircle2 className="w-3 h-3" />
        High Confidence
      </div>
    );
  } else if (confidence >= 50) {
    return (
      <div className="inline-flex items-center gap-1 px-2 py-1 bg-yellow-100 text-yellow-800 rounded-full text-xs font-medium">
        <AlertTriangle className="w-3 h-3" />
        Medium Confidence
      </div>
    );
  } else {
    return (
      <div className="inline-flex items-center gap-1 px-2 py-1 bg-red-100 text-red-800 rounded-full text-xs font-medium">
        <AlertCircle className="w-3 h-3" />
        Low Confidence
      </div>
    );
  }
}
