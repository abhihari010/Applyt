import { useEffect, useRef, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Link, useSearchParams } from "react-router-dom";
import { billingApi } from "../api";
import { useAuth } from "../hooks/useAuth";

export default function PlanSettings() {
  const { user } = useAuth();
  const [params, setParams] = useSearchParams();
  const justPaid = params.get("checkout") === "success";
  const startCheckout = params.get("checkout") === "start";
  const started = useRef(false);
  const [slow, setSlow] = useState(false);
  const [leaving, setLeaving] = useState(false);
  const [failed, setFailed] = useState(false);

  // The Back button on Stripe's page can bring this one back as it was, with the buttons still disabled.
  useEffect(() => {
    const onShow = () => setLeaving(false);
    window.addEventListener("pageshow", onShow);
    return () => window.removeEventListener("pageshow", onShow);
  }, []);

  useEffect(() => {
    if (!justPaid) return;
    const timer = setTimeout(() => setSlow(true), 60_000);
    return () => clearTimeout(timer);
  }, [justPaid]);

  const { data: billing, isError } = useQuery({
    queryKey: ["billing", user?.id],
    queryFn: () => billingApi.get().then((res) => res.data),
    // Stripe tells the server about a payment separately, usually within seconds of the user coming back.
    refetchInterval: ({ state }) => (justPaid && !slow && state.data?.plan === "FREE" ? 2000 : false),
  });

  const goTo = async (page: "checkout" | "portal") => {
    setLeaving(true);
    setFailed(false);
    try {
      const { data } = await billingApi[page]();
      window.location.assign(data.url);
    } catch {
      setFailed(true);
      setLeaving(false);
    }
  };

  // Someone who chose Pro before logging in goes straight to checkout, unless they can't upgrade.
  useEffect(() => {
    if (!startCheckout || !billing || started.current) return;
    started.current = true;
    // Taken out of the address first, so the Back button on Stripe's page doesn't open checkout again.
    setParams({ tab: "plan" }, { replace: true });
    if (billing.canUpgrade) void goTo("checkout");
  }, [startCheckout, billing]);

  if (isError) {
    return (
      <div className="surface p-6 text-sm text-red-800" role="alert">
        Couldn't load your plan. Reload the page to try again.
      </div>
    );
  }
  if (!billing) return <div className="surface p-6 text-sm text-neutral-600">Loading your plan…</div>;

  const pro = billing.plan === "PRO";
  const confirming = justPaid && !pro;
  return (
    <div className="surface p-6">
      <h2 className="mb-4 text-xl font-semibold">
        {confirming ? "Confirming your payment" : pro ? "Pro plan" : "Free plan"}
      </h2>
      {!confirming && (
        <p className="text-sm text-neutral-700">
          {pro ? billing.proLimit : billing.freeLimit} assistant messages a month.
          {billing.canUpgrade && ` Pro gives you ${billing.proLimit}. You'll see the price before you pay.`}
        </p>
      )}
      {justPaid && (
        <p className="mt-4 text-sm font-medium text-green-800" role="status">
          {pro
            ? "Thanks! You're on Pro."
            : slow
              ? "This is taking longer than usual. Reload the page in a few minutes."
              : "Thanks! This usually takes a few seconds."}
        </p>
      )}
      {failed && (
        <p className="mt-4 text-sm text-red-800" role="alert">
          Couldn't open the billing page. Please try again.
        </p>
      )}
      <div className="mt-6 flex flex-wrap gap-3">
        {billing.canUpgrade && !confirming && (
          <button type="button" className="btn-primary" disabled={leaving} onClick={() => goTo("checkout")}>
            Upgrade to Pro
          </button>
        )}
        {billing.canManage && (
          <button type="button" className="btn-secondary" disabled={leaving} onClick={() => goTo("portal")}>
            Manage billing
          </button>
        )}
      </div>
      {billing.canUpgrade && !confirming && (
        <p className="mt-4 text-sm text-neutral-600">
          Renews monthly until you cancel. See the{" "}
          <Link to="/pricing" className="underline">
            pricing
          </Link>
          ,{" "}
          <Link to="/terms-of-service" className="underline">
            terms and refund rules
          </Link>
          , and{" "}
          <Link to="/privacy-policy" className="underline">
            privacy policy
          </Link>
          .
        </p>
      )}
    </div>
  );
}
