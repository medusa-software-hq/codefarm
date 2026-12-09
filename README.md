# Codefarm

Codefarm's application code. Its infrastructure is in [codefarm-infra](https://github.com/medusa-software-hq/codefarm-infra).

Changes are proposed as pull requests and checked there.

## Local development

Run the database (in Docker), the service, then the frontend, and open the URL Vite prints:

```sh
task database
task gradle:runService
task frontend:dev
```

The frontend's dev server stands in for the Gateway, forwarding `/api/*` to the service, which names a fixed caller locally instead of reading IAP's headers.

## How it works

The origin is one image that runs in one of two roles, named by `CODEFARM_ROLE`:

- The **service** (`service`) answers the API. It keeps each person's conversations in PostgreSQL, and when a message comes, it saves it with a job to answer it, and tells the worker.
- The **worker** (`worker`) runs the agent: it claims a job, asks the model, runs the tools the model calls, and asks again until the model answers without calling any. It saves every step as it goes, and the answer being written every 300 ms, so the browser follows the answer by reading the conversation again, and a job whose worker stopped is carried on by the next from its last saved step. It holds each job under a lease it renews, so a job is run by one worker at a time.

Locally, and in the tests, one process does both (`all`).

The agent's tools are its own: files kept for each conversation, which it can list, read, write and delete, and which the page shows beside the conversation; and a calculator. Nothing runs outside the worker.

The service tells the worker about a job at `codefarm.worker.url`; otherwise the worker looks for jobs only as it starts and once an hour, so that the database, Neon in the cluster, can suspend while nobody uses it.

The model is the one the worker is configured with (`codefarm.llm.*`): by default DeepSeek V4 Flash through OpenRouter, after a system prompt of the worker's own (`codefarm.llm.system-prompt`). Locally, give it an OpenRouter key before running the service:

```sh
export CODEFARM_LLM_API_KEY=sk-or-...
```

`CODEFARM_LLM_BASE_URL` and `CODEFARM_LLM_MODEL` point it at another OpenAI-compatible API or model. In the cluster, the key is a file mounted from Secret Manager, named by `CODEFARM_LLM_API_KEY_FILE`, and so is the database's URL, named by `CODEFARM_DATABASE_URL_FILE`, as Neon gives it (`postgresql://…`).
