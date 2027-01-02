import { Link, useNavigate } from "react-router-dom";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import {
  DndContext,
  DragEndEvent,
  DragOverlay,
  DragStartEvent,
  PointerSensor,
  pointerWithin,
  useSensor,
  useSensors,
  useDroppable,
  useDraggable,
} from "@dnd-kit/core";
import { useState, useMemo } from "react";
import { ChevronsRightLeft, Columns3, Search } from "lucide-react";
import api from "../api";
import PriorityBadge from "../components/PriorityBadge";
import { formatDay } from "../dates";
import { useAuth } from "../hooks/useAuth";
import { AppShell, EmptyState, PageHeader, PageLoader } from "../components/AppShell";

const STATUSES = [
  { id: "SAVED", label: "Saved", dot: "bg-neutral-400" },
  { id: "APPLIED", label: "Applied", dot: "bg-brand-600" },
  { id: "OA", label: "Assessment", dot: "bg-accent-500" },
  { id: "INTERVIEW", label: "Interview", dot: "bg-amber-500" },
  { id: "OFFER", label: "Offer", dot: "bg-green-500" },
  { id: "ACCEPTED", label: "Accepted", dot: "bg-emerald-700" },
  { id: "REJECTED", label: "Rejected", dot: "bg-red-500" },
];

const newestFirst = (a: any, b: any) =>
  (b.dateApplied ?? b.createdAt ?? "").localeCompare(a.dateApplied ?? a.createdAt ?? "");

export default function Board() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { user } = useAuth();
  const [activeId, setActiveId] = useState<number | null>(null);
  const [toInterview, setToInterview] = useState<any>(null); // Just moved to Interview
  const [searchQuery, setSearchQuery] = useState("");
  // Stages the user opened or closed. The rest follow the rule in isOpen.
  const [toggled, setToggled] = useState<Record<string, boolean>>({});
  const [dateRange, setDateRange] = useState("all");

  const sensors = useSensors(
    useSensor(PointerSensor, {
      activationConstraint: {
        distance: 8,
      },
    })
  );

  const { data: applications = [], isLoading } = useQuery({
    queryKey: ["applications"],
    queryFn: async () => {
      const response = await api.get("/apps");
      const data = response.data.content || response.data;
      return Array.isArray(data) ? data : [];
    },
  });

  // Filter applications
  const filteredApplications = useMemo(() => {
    if (!Array.isArray(applications)) return [];

    let filtered = applications;

    // Filter out archived applications unless user preference says to show them
    if (!user?.showArchivedApps) {
      filtered = filtered.filter((app: any) => !app.archived);
    }

    // Search filter
    if (searchQuery) {
      filtered = filtered.filter(
        (app: any) =>
          app.company?.toLowerCase().includes(searchQuery.toLowerCase()) ||
          app.role?.toLowerCase().includes(searchQuery.toLowerCase()) ||
          app.location?.toLowerCase().includes(searchQuery.toLowerCase())
      );
    }

    // Date range filter
    if (dateRange !== "all" && filtered.length > 0) {
      const now = new Date();
      const days = parseInt(dateRange);
      const cutoffDate = new Date(now.getTime() - days * 24 * 60 * 60 * 1000);

      filtered = filtered.filter((app: any) => {
        if (!app.dateApplied) return false;
        const appDate = new Date(app.dateApplied);
        return appDate >= cutoffDate;
      });
    }

    return filtered;
  }, [
    applications,
    searchQuery,
    dateRange,
    user?.showArchivedApps,
  ]);

  const updateStatusMutation = useMutation({
    mutationFn: async ({ id, status }: { id: number; status: string }) => {
      await api.patch(`/apps/${id}/status`, { status });
    },
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ["applications"] });
    },
  });

  const handleDragStart = (event: DragStartEvent) => {
    setActiveId(event.active.id as number);
  };

  const handleDragEnd = (event: DragEndEvent) => {
    const { active, over } = event;

    if (over && active.id !== over.id) {
      const applicationId = active.id as number;
      const newStatus = over.id as string;
      const moved = applications.find((app: any) => app.id === applicationId);
      if (moved?.status === newStatus) {
        setActiveId(null);
        return;
      }

      queryClient.setQueryData(["applications"], (old: any) => {
        if (!Array.isArray(old)) return old;
        return old.map((app: any) =>
          app.id === applicationId ? { ...app, status: newStatus } : app
        );
      });
      updateStatusMutation.mutate(
        { id: applicationId, status: newStatus },
        { onSuccess: () => setToInterview(newStatus === "INTERVIEW" ? moved : null) },
      );
    }

    setActiveId(null);
  };

  const handleDragCancel = () => {
    setActiveId(null);
  };

  const getApplicationsByStatus = (status: string) => {
    if (!Array.isArray(filteredApplications)) return [];
    return filteredApplications.filter((app: any) => app.status === status).sort(newestFirst);
  };

  // Empty stages and Rejected start as narrow strips, except that a search shows what it found.
  const isOpen = (status: string, count: number) =>
    toggled[status] ?? (count > 0 && (status !== "REJECTED" || Boolean(searchQuery)));

  const activeApplication = Array.isArray(filteredApplications)
    ? filteredApplications.find((app: any) => app.id === activeId)
    : null;

  if (isLoading) {
    return <PageLoader label="Loading board" />;
  }

  return (
    <AppShell maxWidth="full">
      <PageHeader
        title="Application Board"
        metric={`${filteredApplications.length} applications`}
        actions={
          <div className="flex flex-col gap-3 sm:flex-row">
            <div className="relative sm:w-80">
              <Search className="absolute left-3 top-1/2 h-5 w-5 -translate-y-1/2 text-neutral-400" aria-hidden="true" />
              <input
                type="search"
                aria-label="Search applications"
                placeholder="Search company, role or location"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                className="field pl-10"
              />
            </div>
            <select
              aria-label="Date applied"
              value={dateRange}
              onChange={(e) => setDateRange(e.target.value)}
              className="field sm:w-44"
            >
              <option value="all">All time</option>
              <option value="7">Last 7 days</option>
              <option value="30">Last 30 days</option>
              <option value="90">Last 90 days</option>
            </select>
          </div>
        }
      />
          {filteredApplications.length === 0 && (
            <EmptyState
              icon={Columns3}
              title="No cards match this board"
              description="Change the search or dates to see your applications by stage."
            />
          )}

          {toInterview && (
            <div
              role="status"
              className="mb-6 flex flex-wrap items-center justify-between gap-3 rounded-lg border border-brand-200 bg-brand-50 p-4 text-sm text-brand-900"
            >
              <p>
                {toInterview.company} moved to Interview. Practice likely questions, with your notes and contacts next to them.
              </p>
              <div className="flex gap-2">
                <Link to={`/applications/${toInterview.id}?tab=prep`} className="btn-secondary">
                  Get ready
                </Link>
                <button type="button" className="btn-secondary" onClick={() => setToInterview(null)}>
                  Not now
                </button>
              </div>
            </div>
          )}

          <DndContext
            sensors={sensors}
            collisionDetection={pointerWithin} // So a wide card can be dropped on a narrow strip
            onDragStart={handleDragStart}
            onDragEnd={handleDragEnd}
            onDragCancel={handleDragCancel}
          >
            {filteredApplications.length > 0 && (
              <div className="flex flex-col gap-3 xl:h-[calc(100dvh-13rem)] xl:min-h-[26rem] xl:flex-row">
                {STATUSES.map((status) => {
                  const cards = getApplicationsByStatus(status.id);
                  const open = isOpen(status.id, cards.length);
                  return (
                    <Column
                      key={status.id}
                      status={status}
                      applications={cards}
                      open={open}
                      onToggle={() => setToggled((now) => ({ ...now, [status.id]: !open }))}
                      onCardClick={(id: string) => navigate(`/applications/${id}`)}
                    />
                  );
                })}
              </div>
            )}

            <DragOverlay>
              {activeApplication && <BoardCard application={activeApplication} className="rotate-2 shadow-soft-lg" />}
            </DragOverlay>
          </DndContext>
    </AppShell>
  );
}

function Column({ status, applications, open, onToggle, onCardClick }: any) {
  const { setNodeRef, isOver } = useDroppable({ id: status.id });
  const over = isOver ? "border-brand-600 bg-brand-50" : "border-neutral-200 bg-neutral-100/70";
  const dot = <span className={`order-first h-2.5 w-2.5 shrink-0 rounded-full ${status.dot}`} aria-hidden="true" />;

  if (!open) {
    return (
      <section ref={setNodeRef} aria-label={status.label} className={`shrink-0 rounded-lg border xl:w-12 transition-colors ${over}`}>
        <button
          type="button"
          aria-expanded={false}
          aria-label={`Show ${status.label}, ${applications.length}`}
          onClick={onToggle}
          className="flex w-full items-center gap-3 rounded-lg px-4 py-3 text-sm xl:h-full xl:flex-col xl:px-0 xl:py-4 font-semibold text-neutral-700 hover:bg-white"
        >
          {dot}
          <span className="tabular-nums text-neutral-500">{applications.length}</span>
          <span className="-order-1 xl:order-none xl:[writing-mode:vertical-rl]">{status.label}</span>
        </button>
      </section>
    );
  }

  return (
    <section
      ref={setNodeRef}
      aria-label={status.label}
      className={`flex min-w-0 flex-col xl:flex-1 xl:basis-0 rounded-lg border transition-colors ${over}`}
    >
      <div className="flex items-center gap-2 py-2 pl-4 pr-2">
        {dot}
        <h2 className="min-w-0 truncate font-semibold text-neutral-900">{status.label}</h2>
        <span className="text-sm font-semibold tabular-nums text-neutral-500">{applications.length}</span>
        <button
          type="button"
          aria-expanded={true}
          aria-label={`Hide ${status.label}`}
          onClick={onToggle}
          className="ml-auto rounded-md p-2 text-neutral-500 hover:bg-white hover:text-neutral-900"
        >
          <ChevronsRightLeft className="h-4 w-4" aria-hidden="true" />
        </button>
      </div>
      <div className="max-h-[60dvh] flex-1 space-y-2 overflow-y-auto px-2 pb-2 xl:max-h-none">
        {applications.map((application: any) => (
          <DraggableCard
            key={application.id}
            application={application}
            onClick={() => onCardClick(application.id)}
          />
        ))}
        {applications.length === 0 && (
          <p className="py-8 text-center text-sm text-neutral-500">Drop cards here</p>
        )}
      </div>
    </section>
  );
}

function DraggableCard({ application, onClick }: any) {
  const { listeners, setNodeRef, isDragging } = useDraggable({ id: application.id });

  return (
    <div ref={setNodeRef} {...listeners} className={isDragging ? "opacity-40" : ""}>
      <BoardCard application={application} onClick={onClick} />
    </div>
  );
}

function BoardCard({ application, onClick, className = "" }: any) {
  const { company, role, dateApplied, priority } = application;
  return (
    <button
      type="button"
      onClick={onClick}
      className={`block w-full rounded-lg border border-neutral-200 bg-white px-3 py-2.5 text-left transition-colors hover:border-brand-600 ${className}`}
    >
      <span className="flex items-start justify-between gap-2">
        <span className="min-w-0 break-words font-semibold leading-5 text-neutral-950">{company}</span>
        {priority && priority !== "MEDIUM" && <PriorityBadge priority={priority} />}
      </span>
      <span className="mt-0.5 line-clamp-2 text-sm leading-5 text-neutral-700">{role}</span>
      {dateApplied && <span className="mt-1 block text-xs text-neutral-500">{formatDay(dateApplied)}</span>}
    </button>
  );
}
