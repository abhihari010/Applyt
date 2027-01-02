import { keepPreviousData, useQuery } from "@tanstack/react-query";
import React, { useEffect, useState } from "react";
import { useNavigate } from "react-router-dom";
import {
  Calendar,
  ExternalLink,
  MapPin,
  Plus,
  RefreshCw,
  Search,
  SearchX,
} from "lucide-react";
import { OpenJob, OpenJobType, jobsApi } from "../api";
import {
  AppShell,
  EmptyState,
  PageHeader,
  SkeletonBlock,
} from "../components/AppShell";

const pageSize = 20;
const filters: { label: string; type?: OpenJobType }[] = [
  { label: "All" },
  { label: "Internships", type: "INTERNSHIP" },
  { label: "New grad", type: "NEW_GRAD" },
];

const OpenJobs = () => {
  const [page, setPage] = useState(0);
  const [type, setType] = useState<OpenJobType>();
  const [searchText, setSearchText] = useState("");
  const [search, setSearch] = useState("");
  const navigate = useNavigate();

  // Search once the user pauses, not on every letter.
  useEffect(() => {
    if (searchText.trim() === search) return;
    const timer = setTimeout(() => {
      setSearch(searchText.trim());
      setPage(0);
    }, 300);
    return () => clearTimeout(timer);
  }, [searchText, search]);

  const { data, isFetching, isError, refetch } = useQuery({
    queryKey: ["open-jobs", page, type, search],
    queryFn: async () =>
      (
        await jobsApi.getOpenJobs({
          page,
          size: pageSize,
          type,
          search: search || undefined,
        })
      ).data,
    placeholderData: keepPreviousData,
  });
  const openJobs = data?.content ?? [];
  const totalPages = data?.totalPages ?? 0;
  const totalElements = data?.totalElements ?? 0;

  const handleAddApplication = (job: OpenJob) => {
    navigate("/applications/new", { state: { prefillJob: job } });
  };

  return (
    <AppShell>
      <PageHeader
        eyebrow="Market scan"
        title="Open Jobs"
        description="Internships and new grad jobs you can add to your tracked applications."
        metric={data ? `${totalElements.toLocaleString()} listings` : undefined}
        actions={
          <button
            onClick={() => refetch()}
            disabled={isFetching}
            className="btn-primary"
          >
            <RefreshCw className={`h-4 w-4 ${isFetching ? "animate-spin" : ""}`} />
            {isFetching ? "Refreshing" : "Refresh"}
          </button>
        }
      />

      <div className="surface mb-6 flex flex-col gap-3 p-4 sm:flex-row sm:items-center">
        <div className="relative flex-1">
          <Search className="absolute left-3 top-1/2 h-5 w-5 -translate-y-1/2 text-neutral-400" />
          <input
            type="search"
            aria-label="Search open jobs"
            placeholder="Search by company, role, or location..."
            value={searchText}
            onChange={(e) => setSearchText(e.target.value)}
            className="field pl-10"
          />
        </div>
        <div role="group" aria-label="Job type" className="flex flex-wrap gap-2">
          {filters.map((filter) => (
            <button
              key={filter.label}
              aria-pressed={type === filter.type}
              onClick={() => {
                setType(filter.type);
                setPage(0);
              }}
              className={type === filter.type ? "btn-primary" : "btn-secondary"}
            >
              {filter.label}
            </button>
          ))}
        </div>
      </div>

      {isError && (
        <div
          role="alert"
          className="mb-6 rounded-lg border border-red-200 bg-red-50 px-4 py-3 text-red-800"
        >
          We couldn't load open jobs. Please try again.
        </div>
      )}

      {isFetching && openJobs.length === 0 ? (
        <div className="space-y-3">
          {[0, 1, 2, 3, 4].map((item) => (
            <SkeletonBlock key={item} className="h-24" />
          ))}
        </div>
      ) : isError && !data ? null : openJobs.length === 0 && (search || type) ? (
        <EmptyState
          icon={SearchX}
          title="No jobs match"
          description="Try fewer words, or a different job type."
        />
      ) : openJobs.length === 0 ? (
        <EmptyState
          icon={SearchX}
          title="No open jobs available"
          description="The feed is quiet right now. Refresh later or add a role manually if you already have a link."
        />
      ) : (
        <div className="surface overflow-hidden">
          <ul className="divide-y divide-neutral-200">
            {openJobs.map((job, index) => (
              <li
                key={`${job.company}-${job.role}-${index}`}
                className="animate-stagger-in hover:bg-brand-50/40"
                style={{ "--stagger": index } as React.CSSProperties}
              >
                <div className="px-5 py-4">
                  <div className="flex flex-col gap-4 lg:flex-row lg:items-center lg:justify-between">
                    <div className="flex-1">
                      <h3 className="text-lg font-semibold text-neutral-950">
                        {job.role}
                      </h3>
                      <p className="mt-1 text-sm text-neutral-600">
                        {job.company} ·{" "}
                        {job.type === "NEW_GRAD" ? "New grad" : "Internship"}
                      </p>
                      <div className="mt-2 flex flex-wrap items-center gap-4 text-sm text-neutral-500">
                        <span className="inline-flex items-center gap-1.5">
                          <MapPin className="h-4 w-4 shrink-0" />
                          <span className="line-clamp-2" title={job.location}>
                            {job.location}
                          </span>
                        </span>
                        <span className="inline-flex items-center gap-1.5 font-mono">
                          <Calendar className="h-4 w-4" />
                          {new Date(job.datePosted).toLocaleDateString()}
                        </span>
                      </div>
                    </div>
                    <div className="flex flex-wrap gap-2">
                      <button
                        onClick={() => handleAddApplication(job)}
                        className="btn-primary"
                      >
                        <Plus className="h-4 w-4" />
                        Add
                      </button>
                      <a
                        href={job.jobUrl}
                        target="_blank"
                        rel="noopener noreferrer"
                        className="btn-secondary"
                      >
                        <ExternalLink className="h-4 w-4" />
                        Apply
                      </a>
                    </div>
                  </div>
                </div>
              </li>
            ))}
          </ul>
        </div>
      )}

      {totalPages > 1 && (
        <div className="mt-6 flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div className="font-mono text-sm text-neutral-500">
            Showing {page * pageSize + 1} to{" "}
            {Math.min((page + 1) * pageSize, totalElements)} of{" "}
            {totalElements.toLocaleString()} jobs
          </div>
          <div className="flex flex-wrap gap-2">
            <button
              onClick={() => setPage(page - 1)}
              disabled={page === 0 || isFetching}
              className="btn-secondary"
            >
              Previous
            </button>
            <span className="px-4 py-2 font-mono text-sm text-neutral-700">
              Page {page + 1} of {totalPages}
            </span>
            <button
              onClick={() => setPage(page + 1)}
              disabled={page >= totalPages - 1 || isFetching}
              className="btn-secondary"
            >
              Next
            </button>
          </div>
        </div>
      )}

      {totalPages <= 1 && openJobs.length > 0 && (
        <div className="mt-6 text-center font-mono text-sm text-neutral-500">
          Showing all {totalElements} job{totalElements !== 1 ? "s" : ""}
        </div>
      )}
    </AppShell>
  );
};

export default OpenJobs;
