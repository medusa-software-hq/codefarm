# Codefarm

Codefarm's application code. This branch holds the first generation, which is no longer built or deployed; the second generation is on `trunk/gen2`, deployed with the infrastructure in [codefarm-gen2-infra](https://github.com/medusa-software-hq/codefarm-gen2-infra).

Changes are proposed as pull requests and checked there.

## Local development

Give the worker an OpenRouter key and a GitHub token that can push to the repositories tasks work on and open pull requests there, run the local stack, then the frontend, and open the URL Vite prints:

```sh
export CODEFARM_LLM_API_KEY=sk-or-...
export CODEFARM_GITHUB_TOKEN=github_pat_...
task gradle:runStack
task frontend:dev
```

The local stack (`backend/local-stack`) starts a fresh embedded PostgreSQL, the worker and the service in one process, with the service on port 8080. `CODEFARM_LLM_BASE_URL` and `CODEFARM_LLM_MODEL` point it at another OpenAI-compatible API or model. Tasks' sandboxes are daemons in the same process, each in a temporary directory: they're not isolated, so their commands run as you.

The frontend's dev server stands in for the Gateway, forwarding `/api/*` to the service, which names a fixed caller locally instead of reading IAP's headers. Programs call the API with keys made in the frontend, under "API keys", at `http://localhost:8082/impl/api/*`.

## API keys

People call the API from programs with keys of their own, each acting as the person who made it: `Authorization: Bearer cf_…`, at the environment's `api.` host in place of its `app.` one, e.g. `https://api.staging.codefarm.internal.medusa.software/cycles`, where the paths are the frontend's without `/api`. IAP isn't on for that host, so it signs nobody in.

The API is what its OpenAPI document, [`api.yaml`](backend/service/app/src/main/resources/openapi/api.yaml), says: the service's controllers implement interfaces Fabrikt generates from it, with the models they take and answer with, so changing the API starts with the document. The `api.` host's root names it, as `{"openapi_url": "https://api.…/openapi.yaml"}`, and serves it at that URL; both are open to anyone, while every other path takes a key. The keys' own API isn't in it, as programs can't call it.

The service listens on two ports. On 8080, behind IAP, it tells callers by the headers IAP sets, and serves the keys' own API (`/impl/api/api-keys`), where people make, list and revoke them. On 8082, which the `api.` host routes to, it tells callers by their keys alone: it reads no header IAP sets, which anyone could set there, and doesn't serve the keys' own API, so a key can't make or revoke keys. Only a key's SHA-256 is kept, so a key is shown once, as it's made.

## How it works

Codefarm runs coding agents on tasks. A task is a change meant to end in a commit or a few, described by a person, who picks the GitHub repositories it's in from Codefarm's list of repositories. That list is one for everyone, as Codefarm reaches GitHub with one token: the person adds repositories to it, as `owner/name`, and takes them off, unless a task that wasn't published works on them. Its agent commits its work and submits it to a branch of the task's own in each. The work is then reviewed, if the person asked for it when creating the task: first by an AI, then by the person. Once it's approved, it's published as a pull request in each repository. A review can send the work back to the agent with feedback, and so can the person at any stage, which runs the agent again. An agent that ends without submitting anything, e.g. to ask a question, waits for feedback.

Work is organized in cycles. A person has a sequence of them: the past ones, the current one, and drafts of those to come. Each cycle is a graph of tasks, shown as one: a task can depend on others of its cycle. While a cycle is a draft, or the current one being edited, its tasks are drafts, which the person adds, changes, connects and deletes. Only the current cycle runs, which freezes its graph: each task waits until the tasks it depends on are all published, then its agent starts, on a branch that merges their work in each repository they share with it, so its pull requests show theirs too until theirs are merged. If that merge conflicts, the agent is asked to resolve the conflicts and commit the merge first. The cycle is done once all its tasks are published. Stopping a running cycle stops its jobs and takes it back to editing, its tasks that weren't published back to drafts; when it runs again, each agent carries on its log, told of the task's description if it changed. Once the current cycle isn't running, the person starts the next one (the frontend warns first if it isn't done): the current one becomes past, with any task that wasn't published left in it unfinished, and the first draft cycle, or a new one, becomes current. Past cycles don't change; draft ones can be deleted.

Each step is a job: the agent's run, an AI's review, and publishing. The task's stage says which comes next (`draft`, `waiting`, `work`, `ai_review`, `human_review`, `publish` or `published`), and a job that's done moves it on; publishing a task also starts the tasks that waited only for it.

The backend is two deployables, each an image of its own, built with Jib, and the sandbox image:

- The **service** answers the API, to the frontend and to programs with API keys. It keeps the list of repositories, and each person's cycles and tasks, in PostgreSQL, and when their current cycle runs, or a task is given feedback or approved, it saves it with the job that comes next, and tells the worker. It migrates the database as it starts.
- The **worker** runs the jobs. For a run of the agent or a review, it claims the job, starts the job's sandbox, brings the repositories in, asks the model, runs the tools the model calls in the sandbox, and asks again until the model answers without calling any. It saves every step as it goes, and the answer being written every 300 ms, so the browser follows the run by reading the task again, and a job whose worker stopped is carried on by the next from its last saved step, in the same sandbox. It holds each job under a lease it renews, so a job is run by one worker at a time. The sandbox is deleted once the job is over. A reviewer works the same way, in a sandbox of its own with the work submitted checked out, without `write_file` or `submit`, and ends by calling `approve` or `request_changes`. Publishing opens a pull request from the task's branch in each repository the agent submitted to, or updates the one open.
- The **sandbox** image is what each job's sandbox runs: a daemon, and the tools agents work with. In the cluster, a sandbox is a pod of GKE Sandbox (gVisor), in a namespace of its own, on nodes that start only while tasks run.

The sandbox holds no secrets. Its daemon dials out to the worker, with a token that only names its own sandbox, asks for commands (run a shell command, read or write a file, move a file in or out), and answers each. The model's key and the agent loop stay in the worker. Git credentials do too: the worker fetches a repository's default branch, and the task's branch if it's there, and moves them into the sandbox as a Git bundle, and when the agent calls `submit`, it moves the commit out as a bundle and pushes it to the task's branch, with Codefarm's GitHub token, which also opens the pull requests.

The service tells the worker about a job at `/impl/worker/wake`; otherwise the worker looks for jobs only as it starts and once an hour, so that the database, Neon in the cluster, can suspend while nobody uses it. Sandboxes' daemons dial the worker at `/impl/sandbox/*`, on a port of its own.

The model is DeepSeek V4 Flash through OpenRouter by default, after a system prompt of the worker's own, one for the agent and one for reviewers.

## Modules

A folder under `backend` is either a module, with `src`, or a group of modules, never both.

- `common`: logging and reading settings from the environment, shared by the deployables.
- `storage`: the database, its migrations and the stores over it.
- `service/app`, `worker/app`: each deployable's code, started explicitly by its starter with everything it needs.
- `service/gke`, `worker/gke`: each deployable's entry point in the cluster, reading its settings from the environment, and its image. The worker's starts tasks' sandboxes as pods.
- `sandbox/protocol`: what the sandbox's daemon and the worker say to each other.
- `sandbox/app`: the daemon, started explicitly by its starter.
- `sandbox/image`: the daemon's entry point in a sandbox, and the sandbox image's Dockerfile.
- `local-stack`: both deployables in one process, with sandboxes in it too, for development and the end-to-end tests.

In the cluster, the service reads `CODEFARM_DATABASE_URL_FILE` and `CODEFARM_WORKER_URL`, and listens on 8080 behind IAP and on 8082 for API keys. The worker reads `CODEFARM_DATABASE_URL_FILE`, `CODEFARM_LLM_API_KEY_FILE` and `CODEFARM_GITHUB_TOKEN_FILE`, and where sandboxes go: `CODEFARM_SANDBOX_NAMESPACE`, `CODEFARM_SANDBOX_IMAGE` and `CODEFARM_SANDBOX_WORKER_URL`, where their daemons dial it. The files are mounted from Secret Manager; the database's URL is as Neon gives it (`postgresql://…`). Each is required: a deployable missing one does not start. A sandbox's daemon reads `CODEFARM_WORKER_URL` and `CODEFARM_SANDBOX_TOKEN`, which the worker gives its pod.
