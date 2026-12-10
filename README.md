# Codefarm

Codefarm's application code. Its infrastructure is in [codefarm-infra](https://github.com/medusa-software-hq/codefarm-infra).

Changes are proposed as pull requests and checked there.

Where Codefarm is going is in [docs/design.md](docs/design.md).

## Local development

Give the worker an OpenRouter key, run the local stack, then the frontend, and open the URL Vite prints:

```sh
export CODEFARM_LLM_API_KEY=sk-or-...
task gradle:runStack
task frontend:dev
```

The local stack (`backend/local-stack`) starts a fresh embedded PostgreSQL, the worker and the service in one process, with the service on port 8080. `CODEFARM_LLM_BASE_URL` and `CODEFARM_LLM_MODEL` point it at another OpenAI-compatible API or model.

The frontend's dev server stands in for the Gateway, forwarding `/api/*` to the service, which names a fixed caller locally instead of reading IAP's headers.

## How it works

The backend is two deployables, each an image of its own, built with Jib:

- The **service** answers the API. It keeps each person's conversations in PostgreSQL, and when a message comes, it saves it with a job to answer it, and tells the worker. It migrates the database as it starts.
- The **worker** runs the agent: it claims a job, asks the model, runs the tools the model calls, and asks again until the model answers without calling any. It saves every step as it goes, and the answer being written every 300 ms, so the browser follows the answer by reading the conversation again, and a job whose worker stopped is carried on by the next from its last saved step. It holds each job under a lease it renews, so a job is run by one worker at a time.

The agent's tools are its own: files kept for each conversation, which it can list, read, write and delete, and which the page shows beside the conversation; and a calculator. Nothing runs outside the worker.

The service tells the worker about a job at `/impl/worker/wake`; otherwise the worker looks for jobs only as it starts and once an hour, so that the database, Neon in the cluster, can suspend while nobody uses it.

The model is DeepSeek V4 Flash through OpenRouter by default, after a system prompt of the worker's own.

## Modules

A folder under `backend` is either a module, with `src`, or a group of modules, never both.

- `common`: logging and health, shared by both deployables.
- `storage`: the database, its migrations and the stores over it.
- `service/app`, `worker/app`: each deployable's code, started explicitly by its starter with everything it needs.
- `service/gke`, `worker/gke`: each deployable's entry point in the cluster, reading its settings from the environment, and its image.
- `local-stack`: both deployables in one process, for development and the end-to-end tests.

In the cluster, the service reads `CODEFARM_DATABASE_URL_FILE` and `CODEFARM_WORKER_URL`, and the worker reads `CODEFARM_DATABASE_URL_FILE` and `CODEFARM_LLM_API_KEY_FILE`. The files are mounted from Secret Manager; the database's URL is as Neon gives it (`postgresql://…`). Each is required: a deployable missing one does not start.
