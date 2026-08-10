# doc-feedback-triage-agent

## Overview

`doc-feedback-triage-agent` illustrates a simplified, end-to-end
[BPMN](https://docs.camunda.io/docs/components/modeler/bpmn/) flow for
handling feedback on developer documentation: the kind of process that
might run after a reader clicks "submit" on a feedback widget. A comment
comes in; the process classifies it, automatically discards it if it looks
like spam, otherwise routes it to a person for a quick sanity check, and
then files a GitHub issue reflecting the reviewed classification.

It's a small, complete example of a common automation pattern: use an LLM
for a judgment call that doesn't need to be perfect (classification), keep a
human in the loop before anything external happens (review), and let a
workflow engine (Camunda 8, here) handle the sequencing, branching, and
state in between, including one step that runs fully automatically and
another that waits on a person, within the same process.

## The BPMN process

```mermaid
flowchart LR
    Start([Start]) --> Classify["Classify Feedback<br/>(Java worker, Claude Haiku 4.5)"]
    Classify --> Gateway{Spam?}
    Gateway -- spam --> Discarded([Discarded])
    Gateway -- not spam --> Review["Review classification<br/>(human, Tasklist)"]
    Review --> File["File GitHub Issue<br/>(Java worker)"]
    File --> Filed([Issue Filed])
```

"Classify Feedback" and "File GitHub Issue" are automated service tasks
handled by Java job workers. "Review classification" is a user task,
completed by a person in Tasklist. See
[Architecture and flow](#architecture-and-flow) below for how each step
actually works.

## Running the demo

> [!NOTE]
> This section assumes some familiarity with Camunda 8: process instances,
> deployments, and job workers. See
> [Introduction to Camunda 8](https://docs.camunda.io/docs/components/concepts/concepts-overview/)
> if these are new concepts.

Prerequisites: a Camunda 8 Self-Managed cluster reachable at
`localhost:26500` (gRPC) / `localhost:8080` (REST), e.g. the
[Helm chart's quick-install path](https://docs.camunda.io/docs/self-managed/deployment/helm/install/quick-install/)
on a local Kubernetes cluster, and a GitHub repo to file issues into.

1. Deploy the process via the
   [deploy resources endpoint](https://docs.camunda.io/docs/apis-tools/orchestration-cluster-api-rest/specifications/create-deployment/)
   (multipart upload; the `resources` field name is required, not the
   filename) or [Camunda Modeler](https://docs.camunda.io/docs/components/modeler/desktop-modeler/deploy-diagram/):
   ```
   curl -u demo:demo -F "resources=@models/doc-feedback-triage.bpmn" \
     http://localhost:8080/v2/deployments
   ```

2. Configure `worker/.env` (gitignored, loaded into JVM system properties at
   startup, never exported into the shell):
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

5. Non-spam instances pause at **Review classification**, a
   [user task](https://docs.camunda.io/docs/components/modeler/bpmn/user-tasks/),
   in [Tasklist](https://docs.camunda.io/docs/components/tasklist/introduction-to-tasklist/)
   for a human to confirm or override the category before the GitHub issue
   is filed.

## Architecture and flow

### The pieces, at a glance

| Piece | What it is |
|---|---|
| **BPMN process definition** (`models/doc-feedback-triage.bpmn`) | The flowchart built for this demo: the steps the feedback goes through, and the order/branching rules between them (e.g. discard if spam, otherwise route to a human first). It's the artifact that defines what "doc-feedback-triage" actually does. Zeebe executes it, turning a diagram into a real, running process rather than just documentation. |
| **[Zeebe](https://docs.camunda.io/docs/components/zeebe/zeebe-overview/)** | Camunda 8's process engine. It reads the flowchart and, for every submission, walks one instance of it through the steps: tracking where that instance currently is, evaluating branches, and creating work items ("jobs") when a step needs something external done. |
| **[Job workers](https://docs.camunda.io/docs/components/concepts/job-workers/)** (`worker/`) | Two small standalone Java programs built for this demo. They demonstrate how external systems (an LLM from Claude, and GitHub) plug into a Camunda process: each one polls Zeebe asking "any jobs of type X?", does the actual work when one shows up, and reports back done/failed. |
| **[The REST API](https://docs.camunda.io/docs/apis-tools/orchestration-cluster-api-rest/orchestration-cluster-api-rest-overview/)** | How anything talks to Zeebe: start a process, fetch jobs, complete a task, etc. Same API whether the caller is a script, a docs-site widget, or Tasklist's own UI. |
| **[Tasklist](https://docs.camunda.io/docs/components/tasklist/introduction-to-tasklist/) / [Operate](https://docs.camunda.io/docs/components/operate/operate-introduction/)** | Camunda's own web UIs, built on top of that same API/data: Tasklist for humans to act on their assigned steps, Operate to inspect any instance's full history and current variables. |

> [!NOTE]
> Zeebe itself has no idea what "documentation feedback" means. It only
> knows it's running a flowchart called `doc-feedback-triage` with some
> named steps. All of the domain meaning (what `page`/`comment`/`category`
> mean, what "spam" means, what to do about it) lives in the BPMN model's
> structure and in the two job workers' code, not in Camunda itself.

### What happens inside Zeebe

A run starts when something calls the
[create process instance](https://docs.camunda.io/docs/apis-tools/orchestration-cluster-api-rest/specifications/create-process-instance/)
endpoint (step 4 above) with a `processDefinitionId` (which flowchart to
run) and a `variables` bag of starting data. Zeebe just stores whatever's
in `variables`; `page` and `comment` only mean something because
`ClassifyFeedbackWorker` is written to expect exactly those two names. In a
production deployment, a docs site's own feedback-widget backend would make
this exact call whenever a reader submitted a comment. This project has no
such widget, so a plain API call stands in for it.

Zeebe creates the instance and walks it through the model. Two of the steps
("Classify Feedback" and "File GitHub Issue") are
**[service tasks](https://docs.camunda.io/docs/components/modeler/bpmn/service-tasks/)**:
steps that require an external program to do the work. When the instance
reaches one, Zeebe creates a **job**: a unit of work tagged with a job type
(e.g. `classify-feedback`), sitting in an internal queue, waiting for a
worker.

Zeebe never calls a worker's code directly; it's the other way around.
Workers continuously ask Zeebe "any jobs of type X?" (polling). This means
the job workers need to already be running for anything to happen after an
instance is started.

### What the job workers do

**`ClassifyFeedbackWorker`** subscribes to job type `classify-feedback`.
When it activates a job, it reads that instance's `page` and `comment`
variables, sends them to Claude Haiku 4.5 with a prompt asking for a strict
JSON classification, and parses the reply into `category` / `summary` /
`confidence`. It then **completes the job**, which does two things at once:
tells Zeebe this step is done, and writes those three new fields back into
the instance's variables, making them available to every step after this
one.

**`FileGithubIssueWorker`** subscribes to job type `file-github-issue`.
When activated, it reads `category`, `summary`, `page`, and `comment` (all
now sitting in the instance's variables; the earlier worker's output is
this worker's input), calls the GitHub REST API to create an issue, and
completes the job with the resulting `issueUrl`.

Neither worker knows anything about the other, or about the overall
flowchart: each just handles its own named job type. Zeebe is what stitches
them into a sequence.

### The full step-by-step flow

1. **Start**: instance created via the API call above, carrying `page` and
   `comment`.
2. **Classify Feedback** (service task): Zeebe creates a `classify-feedback`
   job → `ClassifyFeedbackWorker` picks it up, calls Claude, completes the
   job with `category`/`summary`/`confidence` written back.
3. **[Exclusive gateway](https://docs.camunda.io/docs/components/modeler/bpmn/exclusive-gateways/)
   "Spam?"**: no worker involved here. Zeebe evaluates this itself, using a
   simple expression (`category = "spam"`) against the variables just
   written.
4. **If spam** → straight to the **Discarded** end event. Instance
   complete. No human ever sees it, and no GitHub issue is filed.
5. **If not spam** → **Review classification**, a *user task* (not a
   service task; no worker, no external code). It shows up as an item in
   Tasklist for a person to open, see the AI's classification, and confirm
   or override it.
6. Once a human completes that Tasklist item, the flow continues to **File
   GitHub Issue** (service task): Zeebe creates a `file-github-issue` job →
   `FileGithubIssueWorker` picks it up, files the issue, completes the job
   with `issueUrl`.
7. **Issue Filed**: end event, instance complete.

### Where to see it happen

- **[Tasklist](https://docs.camunda.io/docs/components/tasklist/userguide/using-tasklist/)**:
  the human review step from step 5 shows up here as a task to claim and
  complete.
- **[Operate](https://docs.camunda.io/docs/components/operate/operate-introduction/)**:
  the full audit trail for any instance, covering every variable at every
  point, which branch it took, and whether it's still running or done.
  This is the complete record of what happened, including instances that
  were auto-discarded as spam and never reached a GitHub issue.

## Stack

Camunda 8.9 (Self-Managed, Helm chart `camunda-platform` 14.8.1) · Java 21
(Temurin, LTS) · Spring Boot 3.5.16 + `camunda-spring-boot-3-starter`
8.9.14 · Anthropic Java SDK 2.53.0 (Claude Haiku 4.5) · Spring `RestClient`
for GitHub · Maven.

Spring Boot 3.5's own dependency-management BOM was pinned/overridden in one
place: `httpclient5` is forced to 5.6.3 because `camunda-client-java` 8.9.14
calls a method that only exists from 5.6.3 onward, and Spring's BOM otherwise
downgrades it to 5.5.2.

## What's not included

No Connectors, no Elasticsearch (embedded H2 instead), no HA (single
broker), trimmed deliberately to fit a small local dev cluster. Scale the
Helm values back up for a real multi-broker deployment.
