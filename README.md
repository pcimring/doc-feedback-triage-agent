# doc-feedback-triage-agent

A Camunda 8 process that triages feedback left on developer documentation
pages: an LLM classifies it, spam is discarded automatically, and everything
else goes through a human review step before a GitHub issue is filed.

```mermaid
flowchart LR
    Start([Start]) --> Classify["Classify Feedback<br/>(Java worker, Claude Haiku 4.5)"]
    Classify --> Gateway{Spam?}
    Gateway -- spam --> Discarded([Discarded])
    Gateway -- not spam --> Review["Review classification<br/>(human, Tasklist)"]
    Review --> File["File GitHub Issue<br/>(Java worker)"]
    File --> Filed([Issue Filed])
```

See [`ARCHITECTURE.md`](./ARCHITECTURE.md) for an overview of what this
project demonstrates and a step-by-step walkthrough of how the API call,
Zeebe, the two job workers, and the human review step fit together.

## Components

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
`localhost:26500` (gRPC) / `localhost:8080` (REST) — e.g. the
[Helm chart's quick-install path](https://docs.camunda.io/docs/self-managed/deployment/helm/install/quick-install/)
on a local Kubernetes cluster — and a GitHub repo to file issues into.

1. Deploy the process via the
   [deploy resources endpoint](https://docs.camunda.io/docs/apis-tools/orchestration-cluster-api-rest/specifications/create-deployment/)
   (multipart upload — the `resources` field name is required, not the
   filename) or [Camunda Modeler](https://docs.camunda.io/docs/components/modeler/desktop-modeler/deploy-diagram/):
   ```
   curl -u demo:demo -F "resources=@models/doc-feedback-triage.bpmn" \
     http://localhost:8080/v2/deployments
   ```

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

4. Start a process instance via the
   [create process instance endpoint](https://docs.camunda.io/docs/apis-tools/orchestration-cluster-api-rest/specifications/create-process-instance/)
   (curl, Swagger UI, or [Tasklist's "start process" page](https://docs.camunda.io/docs/components/tasklist/userguide/starting-processes/)
   are interchangeable front ends to the same API) with `page` and `comment`
   variables, e.g.:
   ```json
   {"page": "docs/kubernetes/helm-values.md", "comment": "The helm install command in this doc is missing the --namespace flag"}
   ```

5. Non-spam instances pause at **Review classification** — a
   [user task](https://docs.camunda.io/docs/components/modeler/bpmn/user-tasks/) —
   in [Tasklist](https://docs.camunda.io/docs/components/tasklist/introduction-to-tasklist/)
   for a human to confirm or override the category before the GitHub issue
   is filed.

## What's not included

No Connectors, no Elasticsearch (embedded H2 instead), no HA (single
broker) — trimmed deliberately to fit a small local dev cluster. Scale the
Helm values back up for a real multi-broker deployment.
