# Architecture

## Overview

`doc-feedback-triage-agent` illustrates a simplified, end-to-end BPMN flow
for handling feedback on developer documentation — the kind of process that
might run after a reader clicks "submit" on a feedback widget. A comment
comes in; the process classifies it, automatically discards it if it looks
like spam, otherwise routes it to a person for a quick sanity check, and
then files a GitHub issue reflecting the reviewed classification.

It's a small, complete example of a common automation pattern: use an LLM
for a judgment call that doesn't need to be perfect (classification), keep a
human in the loop before anything external happens (review), and let a
workflow engine — Camunda 8, here — handle the sequencing, branching, and
state in between, including one step that runs fully automatically and
another that waits on a person, within the same process.

The rest of this document walks through every moving part and how they
connect, from the API call that starts a run to the GitHub issue that comes
out the other end. It assumes no prior BPMN or Camunda knowledge.

## The pieces, at a glance

| Piece | What it is |
|---|---|
| **BPMN process definition** (`models/doc-feedback-triage.bpmn`) | The flowchart built for this demo: the steps the feedback goes through, and the order/branching rules between them (e.g. discard if spam, otherwise route to a human first). It's the artifact that defines what "doc-feedback-triage" actually does — Zeebe executes it, turning a diagram into a real, running process rather than just documentation. |
| **Zeebe** | Camunda 8's process engine. It reads the flowchart and, for every submission, walks one instance of it through the steps — tracking where that instance currently is, evaluating branches, and creating work items ("jobs") when a step needs something external done. |
| **Job workers** (`worker/`) | Two small standalone Java programs built for this demo. They demonstrate how external systems — an LLM (Claude) and GitHub — plug into a Camunda process: each one polls Zeebe asking "any jobs of type X?", does the actual work when one shows up, and reports back done/failed. |
| **The REST API** | How anything talks to Zeebe: start a process, fetch jobs, complete a task, etc. Same API whether the caller is a script, a docs-site widget, or Tasklist's own UI. |
| **Tasklist / Operate** | Camunda's own web UIs, built on top of that same API/data — Tasklist for humans to act on their assigned steps, Operate to inspect any instance's full history and current variables. |

> [!NOTE]
> Zeebe itself has no idea what "documentation feedback" means. It only
> knows it's running a flowchart called `doc-feedback-triage` with some
> named steps. All of the domain meaning — what `page`/`comment`/`category`
> mean, what "spam" means, what to do about it — lives in the BPMN model's
> structure and in the two job workers' code, not in Camunda itself.

## Starting a run: the API call

```
POST http://localhost:8080/v2/process-instances
Content-Type: application/json

{
  "processDefinitionId": "doc-feedback-triage",
  "variables": {
    "page": "docs/kubernetes/getting-started.md",
    "comment": "the helm install step is missing --namespace"
  }
}
```

- `processDefinitionId` tells Zeebe which already-deployed flowchart to run.
- `variables` is a free-form JSON bag of starting data. Zeebe just stores
  it — `page` and `comment` only mean something because
  `ClassifyFeedbackWorker` (below) is written to expect exactly those two
  names.
- The response includes a `processInstanceKey` — the ID of that specific
  run, useful for looking it up in Operate.

In a production deployment, a docs site's own feedback-widget backend would
make this exact call whenever a reader submitted a comment. This project has
no such widget — a plain API call stands in for it, demonstrating the
orchestration logic independent of any particular frontend.

Official reference: [Create process instance](https://docs.camunda.io/docs/apis-tools/orchestration-cluster-api-rest/specifications/create-process-instance/).

## What happens inside Zeebe

Zeebe creates the instance and starts walking it through the model. Two of
the steps ("Classify Feedback" and "File GitHub Issue") are **service
tasks** — steps that require an external program to do the work. When the
instance reaches one, Zeebe creates a **job**: a unit of work tagged with a
job type (e.g. `classify-feedback`), sitting in an internal queue, waiting
for a worker.

Zeebe never calls a worker's code directly — it's the other way around.
Workers continuously ask Zeebe "any jobs of type X?" (polling). This means
the job workers need to already be running for anything to happen after an
instance is started.

## What the job workers do

**`ClassifyFeedbackWorker`** — subscribes to job type `classify-feedback`.
When it activates a job, it reads that instance's `page` and `comment`
variables, sends them to Claude Haiku 4.5 with a prompt asking for a strict
JSON classification, and parses the reply into `category` / `summary` /
`confidence`. It then **completes the job**, which does two things at once:
tells Zeebe this step is done, and writes those three new fields back into
the instance's variables — making them available to every step after this
one.

**`FileGithubIssueWorker`** — subscribes to job type `file-github-issue`.
When activated, it reads `category`, `summary`, `page`, and `comment` (all
now sitting in the instance's variables — the earlier worker's output is
this worker's input), calls the GitHub REST API to create an issue, and
completes the job with the resulting `issueUrl`.

Neither worker knows anything about the other, or about the overall
flowchart — each just handles its own named job type. Zeebe is what stitches
them into a sequence.

## The full step-by-step flow

1. **Start** — instance created via the API call above, carrying `page` and
   `comment`.
2. **Classify Feedback** (service task) — Zeebe creates a `classify-feedback`
   job → `ClassifyFeedbackWorker` picks it up, calls Claude, completes the
   job with `category`/`summary`/`confidence` written back.
3. **Gateway "Spam?"** — no worker involved here. This is a decision point
   Zeebe evaluates itself, using a simple expression (`category = "spam"`)
   against the variables just written.
4. **If spam** → straight to the **Discarded** end event. Instance
   complete. No human ever sees it, and no GitHub issue is filed.
5. **If not spam** → **Review classification**, a *user task* (not a
   service task — no worker, no external code). It shows up as an item in
   Tasklist for a person to open, see the AI's classification, and confirm
   or override it.
6. Once a human completes that Tasklist item, the flow continues to **File
   GitHub Issue** (service task) — Zeebe creates a `file-github-issue` job →
   `FileGithubIssueWorker` picks it up, files the issue, completes the job
   with `issueUrl`.
7. **Issue Filed** — end event, instance complete.

## Where to see it happen

- **Tasklist** — the human review step from step 5 shows up here as a task
  to claim and complete.
- **Operate** — the full audit trail for any instance: every variable at
  every point, which branch it took, whether it's still running or done.
  This is the complete record of what happened, including instances that
  were auto-discarded as spam and never reached a GitHub issue.
