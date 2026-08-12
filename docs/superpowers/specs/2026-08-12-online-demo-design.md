# Online demo — design spec

**Date:** 2026-08-12
**Status:** Approved, not yet built

## Context

`doc-feedback-triage-agent` currently only runs locally: Camunda 8
Self-Managed on Rancher Desktop/k3s, two Java job workers via
`mvn spring-boot:run`, driven by curl/Swagger UI/Tasklist. This spec covers
turning it into a live, publicly reachable demo, so a visitor can trigger a
real run and watch it move through the process themselves rather than being
told about it secondhand.

Peter has applied for Camunda's non-commercial Self-Managed license,
describing this exact use case, and is still waiting to hear back.

## Goals

- A visitor can submit `page`/`comment` feedback through a web page, watch it
  classify, and (if not spam) act as the human reviewer themselves in a
  simplified UI, resulting in a real GitHub issue filed in the existing
  sandbox repo (`pcimring/docs-feedback-demo`).
- Everything runs on free-tier infrastructure only.
- The build work is not blocked on the pending Camunda license.

## Non-goals

- Not designing for reuse by future portfolio projects (e.g. the planned
  LangChain project, or a general portfolio site at `petercimring.space`).
  Each gets its own spec later, once it exists.
- No budget beyond free tiers. If free options don't work, the online-demo
  goal is parked rather than paid for.
- No heavier abuse protection than basic rate limiting (see Guardrails).

## Architecture

One free-tier cloud VM (recommended: Oracle Cloud's Always Free ARM tier,
4 OCPU / 24GB RAM) runs the whole backend:

- **Camunda 8 Self-Managed** — same trimmed single-broker, embedded-H2 setup
  already used locally (see `values-local.yaml` in
  `~/projects/camunda/camunda-selfmanaged/helm/`), just deployed to the VM
  instead of local k3s.
- **Both Java job workers** (`ClassifyFeedbackWorker`, `FileGithubIssueWorker`)
  — co-located on the same VM rather than split across a separate host.
  Keeps this to one free tier, one thing to operate, and avoids
  cross-network auth between workers and the engine.
- **Cloudflare Tunnel** (free) in front of the VM — gives HTTPS without
  hand-rolled TLS, and hides the VM's raw IP rather than exposing it
  directly.

**Frontend:** a small page on Vercel, backed by a serverless proxy that:

- Holds the Camunda basic-auth credentials server-side (never sent to the
  browser).
- Forwards process-instance creation
  ([`POST /v2/process-instances`](https://docs.camunda.io/docs/apis-tools/orchestration-cluster-api-rest/specifications/create-process-instance/)).
- Exposes a status-polling endpoint so the frontend can show a run moving
  through classify → gateway → review/discard → issue filed, without the
  browser talking to Camunda directly.
- Wraps the [Tasklist API](https://docs.camunda.io/docs/apis-tools/tasklist-api-rest/tasklist-api-rest-overview/)
  for the review step (see below).

**Review step:** rather than embedding Camunda's real Tasklist UI (built for
authenticated internal users, not anonymous visitors), the frontend gets a
lightweight custom review screen: it lists the pending task via the proxy,
shows the visitor the AI's classification, lets them confirm or override,
and completes the task through the proxy using the same server-side
credentials. Same real backend and real task-completion call as Tasklist
itself, just a simpler visitor-facing skin.

## Guardrails

Basic rate limiting only, on the proxy: a per-IP/session cap on how often
someone can start a new run (implementation detail: likely a cheap store
like Upstash Redis's free tier, since Vercel functions are stateless).
Rationale: Claude Haiku calls are inexpensive enough that worst-case abuse
is a minor cost, not a real risk. GitHub issue-filing stays pointed at the
existing sandbox repo only, unchanged from today.

## Rollout

1. Build everything above now, without waiting on the license. The link
   works end to end but isn't published anywhere: not in the README, not
   linked from LinkedIn or a future portfolio page.
2. In parallel, Peter is asking Mark Sellings and possibly two Camunda
   Sales contacts for help with the pending non-commercial license.
3. Once the license is approved, flip to public: add a live-demo link to
   the README, and update `Positions/camunda.md` accordingly.
4. **Open, deliberately unresolved:** what to do if the license stalls well
   past that outreach playing out — stay private indefinitely, or
   reconsider — is a decision to make at that point, not now. This spec
   does not assume the outcome either way.

Also open, not blocking the build: whether the public URL eventually lives
under a `petercimring.space` subdomain or a default Vercel URL. Low effort
to decide either way once step 3 is reached.

## Decision log

Alternatives considered during brainstorming (2026-08-11/12), for context:

- **Self-host now vs. wait for the license before building anything** —
  chose to self-host and build now, gating only public *exposure* on the
  license, not the build itself. Reasoning: the license question is about
  whether public use requires it, not about whether local/private
  development requires it, and waiting idle for an unresolved application
  wastes time that could go into a working system.
- **Visitors reviewing tasks themselves vs. an auto-approved demo path** —
  chose to let visitors act as the reviewer. It's the most interactive and
  the most honest to the real process; the trade-off (anyone can approve
  content that results in a real, if sandboxed, GitHub issue) is accepted
  given the basic rate limiting above.
- **Guardrail depth** — chose basic rate limiting only over adding a
  CAPTCHA/access-code gate, since the realistic worst case (a few unwanted
  Claude API calls) is cheap, not a security or cost problem worth the
  added friction.
