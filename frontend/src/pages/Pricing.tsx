import { Link } from "react-router-dom";
import { ArrowRight, CheckCircle2 } from "lucide-react";
import Nav from "../components/Nav";
import { useAuth } from "../hooks/useAuth";
import { proIntent } from "../proIntent";

const plans = [
  {
    name: "Free",
    price: "$0",
    description: "The full tracker, for as long as your search takes.",
    features: [
      "Applications, board, and notes",
      "Email reminders and analytics",
      "CSV import and open job listings",
      "Resume match for each job (1 message per check)",
      "Interview prep for each job (1 message each time)",
      "30 AI assistant messages a month",
    ],
  },
  {
    name: "Pro",
    price: "$8",
    description: "For people who lean on the assistant most days.",
    features: [
      "Everything in Free",
      "300 AI assistant messages a month",
      "Cancel anytime in Settings",
    ],
  },
];

export default function Pricing() {
  const { user, isLoading } = useAuth();
  // While the session is still being checked, the signed-in links are safe: they lead to login if there is none.
  const signedIn = Boolean(user) || isLoading;
  const actions = signedIn
    ? [
        { to: "/dashboard", label: "Go to dashboard" },
        { to: "/settings?tab=plan", label: "Go to your plan" },
      ]
    : [
        { to: "/signup", label: "Start free" },
        { to: "/signup", label: "Sign up to get Pro" },
      ];

  return (
    <div className="landing-shell min-h-[100dvh] bg-[#f6f1e8] text-[#22251f]">
      <Nav />
      <main className="landing-grid px-4 py-16 sm:px-6 lg:px-8 lg:py-24">
        <div className="mx-auto max-w-5xl">
          <p className="landing-kicker">Pricing</p>
          <h1 className="mt-4 max-w-3xl text-4xl font-black leading-tight sm:text-6xl">
            Tracking is free. Pay only for more assistant.
          </h1>

          <div className="mt-12 grid gap-5 md:grid-cols-2">
            {plans.map((plan, index) => (
              <section
                key={plan.name}
                aria-label={`${plan.name} plan`}
                className="landing-card flex flex-col p-6 sm:p-8"
              >
                <h2 className="text-2xl font-black">{plan.name}</h2>
                <p className="mt-4">
                  <span className="text-5xl font-black">{plan.price}</span>{" "}
                  <span className="font-semibold text-[#596154]">
                    USD / month
                  </span>
                </p>
                <p className="mt-4 leading-7 text-[#596154]">
                  {plan.description}
                </p>
                <ul className="mb-8 mt-6 grid gap-3">
                  {plan.features.map((feature) => (
                    <li
                      key={feature}
                      className="flex items-center gap-3 text-sm font-semibold text-[#374033]"
                    >
                      <CheckCircle2
                        className="h-4 w-4 shrink-0 text-[#4b7f52]"
                        aria-hidden="true"
                      />
                      {feature}
                    </li>
                  ))}
                </ul>
                <Link
                  to={actions[index].to}
                  onClick={() => {
                    if (!signedIn)
                      plan.name === "Pro"
                        ? proIntent.save()
                        : proIntent.clear();
                  }}
                  className={`landing-button mt-auto inline-flex min-h-12 items-center justify-center gap-3 border border-[#22251f] px-6 py-3 text-sm font-bold ${
                    plan.name === "Pro" ? "bg-[#22251f] text-[#fffaf0]" : ""
                  }`}
                >
                  {actions[index].label}
                  <ArrowRight className="h-4 w-4" aria-hidden="true" />
                </Link>
              </section>
            ))}
          </div>

          <p className="mt-8 text-sm leading-6 text-[#596154]">
            {!signedIn &&
              "Choose Pro and checkout opens after you sign up and log in. "}
            Pro renews monthly until you cancel. Sales tax or VAT may be added,
            and you see the total before you pay. See the{" "}
            <Link to="/terms-of-service" className="underline">
              terms and refund rules
            </Link>{" "}
            and{" "}
            <Link to="/privacy-policy" className="underline">
              privacy policy
            </Link>
            .
          </p>
        </div>
      </main>
    </div>
  );
}
