# AppTracker: Going Agentic (learning roadmap)

## 1. Is Java feasible?
Yes. An agent is a loop:

```
send goal + tool list to the model
  → model says "call tool X with args"
  → your code runs X, sends the result back
  → repeat until the model gives a final answer
```

That's HTTP and JSON, which Java handles well. Java is actually an advantage here: the agent's tools can call your existing services (`ApplicationService` and the rest) directly, with the same ownership checks and the same database.

**Stack:** LangChain4j (Java LLM library) + Google Gemini (free tier).
**Why LangChain4j:** it supports Gemini, Ollama, Claude and OpenAI-compatible providers through one interface, and it runs on Spring Boot 3.2. Spring AI would need Boot 3.4+.

> ⚠ **Gemini free tier:** Google may use free-tier prompts to improve its products. While developing, use a test account with **fake applications**, not real personal data. Switch to a paid tier or another provider before real users touch it.

## 2. Target architecture (where we're heading)

```
React chat panel ──► POST /api/agent/chat
                        │  userId taken from JWT (never from the model)
                     AgentController
                        └─ AgentService ── the loop ──► Gemini
                              └─ Tools (thin wrappers over existing services)
                                   search_applications → ApplicationService.getApplications
                                   get_application     → ApplicationService.getApplicationById
                                   get_analytics       → AnalyticsService.getAnalytics
                                   browse_open_jobs    → ScheduledTaskService.getCachedOpenJobs
                                   update_status   ⚠   → ApplicationService.updateStatus
                                   add_note        ⚠   → NoteService.createNote
                                   create_reminder ⚠   → ReminderService.createReminder
                                   import_job_from_url ⚠ → ImportService.importApplication
⚠ = changes data → user must confirm first
```

### Safety rules (non-negotiable)
1. The **server** sets `userId`. The model never sees it or chooses it.
2. **Read tools** run automatically. **Write tools** pause and ask the user to confirm.
3. Scraped web pages (`import_job_from_url`) are data, not instructions, because a page can try to hijack the agent.
4. Cap the loop (for example 10 tool calls) and rate-limit the endpoint by reusing `RateLimitingFilter`.
5. The API key lives in an environment variable, like your other secrets (`.env.example`, `env-dev.ps1`). It never goes in code or git.

## 3. The steps (we do these one at a time)

Each step has a **goal**, the **concept** you'll learn, and a **done when** check. For each one I explain, you build, and I review.

- [x] **Step 0: Setup.** Get a Gemini API key from Google AI Studio, put it in an env var, and add the LangChain4j Gemini dependency to `pom.xml`.
  *Concept:* how LLM providers authenticate, and why keys stay out of git.
  *Done when:* `mvn compile` passes with the new dependency.

- [x] **Step 1: Hello, model.** A throwaway `main()` that sends one message and prints the reply. No Spring, no tools.
  *Concept:* the request/response shape: messages, roles (system, user, assistant), tokens.
  *Done when:* you can change the system prompt and see the model's behavior change.

- [x] **Step 2: First tool, written by hand.** Describe one read-only tool (`get_analytics`, using fake data for now), detect when the model asks to call it, run it, send the result back, and loop.
  *Concept:* tool specifications (name, description, JSON schema), tool-call requests, the agent loop.
  *Done when:* asking "how's my job search going?" makes the model call your tool and summarize the result.

- [x] **Step 3: Move it into Spring.** Create `AgentService` and `AgentController` (`POST /api/agent/chat`). Get `userId` the same way your other controllers do, and connect `get_analytics` to the real `AnalyticsService`.
  *Concept:* where the agent lives in a layered app; binding identity on the server side.
  *Done when:* a logged-in request returns an answer about *that* user's real (test) data.

- [x] **Step 4: More read tools.** Add `search_applications`, `get_application` and `browse_open_jobs`.
  *Concept:* writing good tool descriptions (the model reads them to decide what to call); multi-step reasoning.
  *Done when:* "Which of my HIGH priority apps are still APPLIED?" works.

- [ ] **Step 5: Write tools + human in the loop.** Add `update_status`, `add_note` and `create_reminder`, but return a pending action instead of executing. A second endpoint confirms or rejects it.
  *Concept:* human-in-the-loop approval, and why agents shouldn't act on their own when the action matters.
  *Done when:* the agent proposes "set Stripe to INTERVIEW?" and nothing changes until you confirm.

- [ ] **Step 6: Guardrails.** Add a loop cap, rate limiting, and test a prompt-injection attempt.
  *Concept:* agent failure modes (infinite loops, runaway cost, injection).
  *Done when:* a test exercises the loop cap, and an injection attempt can't trigger a write without confirmation.

- [ ] **Step 7: Chat UI.** Add a React chat panel with Confirm and Reject buttons for pending actions.
  *Concept:* streaming versus waiting for the whole reply; showing agent actions to the user.

- [ ] **Step 8 (optional): LangChain4j's high-level API.** Rebuild Steps 2–5 using `AiServices` and `@Tool`, and compare it with your hand-written loop.
  *Concept:* what frameworks hide from you, and when that helps.

- [ ] **Later ideas:** a weekly digest email (`@Scheduled` + `EmailService`), saved chat history (`V7__` migration), and exposing the tools over MCP.

### Deliberately skipped
Multi-agent systems, vector databases/RAG, fine-tuning. Your data is structured rows, and SQL-backed tools already cover it.

## 4. Learning resources

**Concepts first (any language)**
1. Building Effective Agents (Anthropic). Covers patterns and when *not* to use agents and is provider-neutral. https://www.anthropic.com/engineering/building-effective-agents
2. Gemini function calling guide. https://ai.google.dev/gemini-api/docs/function-calling

**Java, hands-on**
3. LangChain4j docs: start with "Get Started", "Chat and Language Models", and "Tools (Function Calling)". https://docs.langchain4j.dev/
4. LangChain4j Gemini integration page. https://docs.langchain4j.dev/integrations/language-models/google-ai-gemini
5. LangChain4j examples repo, which has runnable tool and agent examples. https://github.com/langchain4j/langchain4j-examples

**Safety and going further**
6. OWASP Top 10 for LLM Applications (prompt injection, excessive agency). https://genai.owasp.org/llm-top-10/
7. Model Context Protocol, for the MCP idea later. https://modelcontextprotocol.io

