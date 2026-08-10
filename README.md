# doc-feedback-triage-agent

A small, real, end-to-end Camunda 8 process: AI-assisted triage of feedback
left on developer documentation pages, with a human review step before
anything gets filed.

```
Start → Classify Feedback (Java worker, Claude Haiku 4.5)
      → Gateway "Spam?"
          spam     → Discarded
          not spam → Review classification (human, Tasklist)
                    → File GitHub Issue (Java worker)
                    → Issue Filed
```

See [`ARCHITECTURE.md`](./ARCHITECTURE.md) for a step-by-step walkthrough of
how the API call, Zeebe, the two job workers, and the human review step fit
together.

## Why this exists

A demo built to be genuinely run, not just described: a real BPMN process
deployed to a real Camunda 8 cluster, driven by two real job workers, backed
by a real LLM call and a real GitHub API call. Built while ramping up on
Kubernetes/Helm and Camunda 8 specifically to have hands-on, defensible
evidence of that ramp — not just claims of it.

## Architecture

- **`models/doc-feedback-triage.bpmn`** — the process definition (Camunda
  Modeler / Zeebe execution semantics).
- **`worker/`** — a single Spring Boot app hosting two Zeebe job workers:
  - `ClassifyFeedbackWorker` (`classify-feedback`) — sends the page + comment
    to Claude Haiku 4.5, asks for a strict JSON classification
    (`bug` / `docs-gap` / `question` / `spam`), a one-sentence summary, and a
    confidence score.
  - `FileGithubIssueWorker` (`file-github-issue`) — files a GitHub issue
    (title, body, category label) via the GitHub REST API once a human has
    reviewed the classification.
- **Camunda 8.9** (Self-Managed, Helm chart `camunda-platform` 14.8.1) running
  on local k3s (Rancher Desktop), single broker, embedded H2 secondary
  storage, Connectors disabled — a deliberately trimmed footprint for a
  2-CPU/6GB dev VM, not a production topology.

## Stack

Java 21 (Temurin, LTS) · Spring Boot 3.5.16 + `camunda-spring-boot-3-starter`
8.9.14 · Anthropic Java SDK 2.53.0 (Claude Haiku 4.5) · Spring `RestClient`
for GitHub · Maven.

Spring Boot 3.5's own dependency-management BOM was pinned/overridden in one
place: `httpclient5` is forced to 5.6.3 because `camunda-client-java` 8.9.14
calls a method that only exists from 5.6.3 onward, and Spring's BOM otherwise
downgrades it to 5.5.2.

## Running it

Prerequisites: a Camunda 8 Self-Managed cluster reachable at
`localhost:26500` (gRPC) / `localhost:8080` (REST) — e.g. the Helm chart on a
local k3s cluster — and a GitHub repo to file issues into.

1. Deploy the process:
   ```
   zbctl deploy models/doc-feedback-triage.bpmn --insecure
   ```
   (or via Camunda Modeler / the REST API's multipart deploy endpoint — the
   `resources` field name is required, not the filename)

2. Configure `worker/.env` (gitignored, loaded into JVM system properties at
   startup — never exported into the shell):
   ```
   ANTHROPIC_API_KEY=sk-ant-...
   DOC_FEEDBACK_GITHUB_TOKEN=github_pat_...
   ```
   The GitHub token should be a fine-grained PAT scoped to exactly the target
   repo, Issues read/write only.

3. Start the workers:
   ```
   cd worker && mvn spring-boot:run
   ```

4. Start a process instance (via curl, Swagger UI, or Tasklist — all three
   are interchangeable front ends to the same API) with `page` and `comment`
   variables, e.g.:
   ```json
   {"page": "docs/kubernetes/helm-values.md", "comment": "The helm install command in this doc is missing the --namespace flag"}
   ```

5. Non-spam instances pause at **Review classification** in Tasklist for a
   human to confirm or override the category before the GitHub issue is
   filed.

## What's not included

No Connectors, no Elasticsearch (embedded H2 instead), no HA (single
broker) — trimmed deliberately to fit a small local dev cluster. Scale the
Helm values back up for a real multi-broker deployment.
