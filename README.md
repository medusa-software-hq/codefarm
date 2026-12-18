# Codefarm

Codefarm's application code, second generation. Its infrastructure is in [codefarm-gen2-infra](https://github.com/medusa-software-hq/codefarm-gen2-infra).

Changes are proposed as pull requests and checked there.

## Local development

Run the service, then the frontend, and open the URL Vite prints:

```sh
task gradle:runService
task frontend:dev
```

`task gradle:runService` runs `:backend:local-stack:runLocal`: the whole backend, the API and the worker in one process, on port 8080, over a fresh embedded PostgreSQL unless `CODEFARM_DATABASE_URL` names one (a JDBC URL, or a connection string as Neon gives it), with `dev@localhost` (or `CODEFARM_LOCAL_CALLER`) as the one caller, as there's no IAP. The frontend's dev server stands in for the Gateway, forwarding `/api/*` to it.

## How it works

Codefarm is served at `https://app.codefarm-gen2.internal.medusa.software`, behind IAP, through the organization's shared Gateway. Paths under `/api/` go to the service; everything else goes to the frontend.

The API is RPC, not REST: each method is a path of its own, like `/api/dumpCycle`, with no IDs in it, called with its arguments as a JSON body (an `XRequest`) and answering with JSON (an `XResponse`). Every method is called by `POST`. `QUERY` would suit the methods that only read (`summarize…`, `dump…`), but Google's load balancer doesn't pass it on. Errors are 4xx/5xx with `{"error": {"code": "…", "message": "…"}}`, where `code` is a stable string to switch on. Streams (`observe…`, `watch…`) are server-sent events over `POST`, read with fetch streaming; the load balancer keeps them open for up to an hour, and clients reconnect.

IAP signs people in, and the service tells them by the email IAP names; someone new gets a current cycle to plan in.

The backend runs as two Deployments over a Neon PostgreSQL, each from an image of its own built with Jib:

- The **service** (`backend/main-primary`, image `primary`) answers the API. It reads the database's password from Secret Manager at startup, as `service@` through Workload Identity. The same image, run as `migrate`, migrates the database in a Job that CI runs before either Deployment rolls out.
- The **worker** (`backend/main-worker`, image `worker`) claims jobs and runs the agents. It reads the database's password, the model's key, the GitHub token and the Sprites token, as `worker@`, which alone can read the last three. Without one, it fails to start, and Kubernetes keeps restarting it.

They signal each other through Pub/Sub, with Google's client: the topic `jobs` wakes the worker, and `changes` tells readers in any pod to read again. Signals carry no data and may be lost; Postgres stays the source of truth. Nothing polls the database, so Neon suspends while nothing happens.

- The **frontend** (`frontend`) is a React app built with Vite, served by nginx from an image of its own. Its UI (`src/ui`) comes from the prototype of PR 43; `src/api.ts` reads the service's dumps into the shapes it draws, and follows a cycle through `observeCycle`.

## Deployment

Each push to `trunk/gen2` is checked, then deployed by [the Deploy workflow](.github/workflows/deploy.yml), as `deployer@` of gen2's production project, which codefarm-gen2-infra declares. It pushes both images to gen2's Artifact Registry, pins them by digest in the manifests under `deploy/`, migrates the database in a Job, applies the manifests with Kustomize in the `codefarm-gen2-production` namespace, and waits for the rollout. The apply prunes: what `deploy/` no longer declares, among the objects it labels `app.kubernetes.io/part-of: codefarm-gen2`, is deleted, so renaming or dropping an object there needs no manual cleanup. What runs in the namespace (Deployments, Services, the HTTPRoute and its IAP and health-check policies) is declared here; codefarm-gen2-infra and organization-infra provision what lasts around it.

## Modules

A folder under `backend` is either a module, with `src`, or a group of modules, never both.

The modules follow the [gen2 blueprint](https://claude.ai/artifact/BTvhTwHDTrrLYnKGZdwsEg): controllers and job handlers call services, and services call stores. Each layer is a module, so the build enforces the boundaries.

- `core`: words every module may use, with no layer's shape: IDs, states, verdicts, job descriptions (`WorkJob`), run items (`RunItem`), and the log context's keys.
- `gcp-support`: what the production entry points need on Google Cloud, through Google's clients: logs as Cloud Logging reads them, Secret Manager, the cluster's database settings, and the signals over Pub/Sub. Only `main-primary` and `main-worker` depend on it.
- `storage`: the database, its Flyway migrations and the stores over it. It's the only module that knows jOOQ, whose code is generated from the migrations applied to an embedded PostgreSQL (`./gradlew :backend:storage:generateJooq`, run by every build that needs it). Only it can open a `Transaction`; services pass theirs down to stores.
- `channel`: hints that something changed, which carry no data: the `ChangeHerald` and `ChangeLookout` that readers watch, and the `JobBell` that wakes the worker. In one process they live in memory; across processes, `gcp-support` carries them over Pub/Sub.
- `domain-logic`: transactions, rules, typed outcomes, and the dumps the API returns, assembled from the stores' records by pure functions. It depends on `storage` as `implementation`, so nothing above it can name a `Transaction`.
- `web-api`: HTTP for the frontend on Ktor (its CIO engine, which GraalVM's Native Image supports), the caller, requests and responses, and outcomes mapped to status codes, started explicitly by its starter.
- `worker`: the dispatcher that claims jobs, the agent loop, and the handlers that do the jobs, over GitHub and Sprites.
- `main-primary`: the primary image's one entry point, `serve` or `migrate`.
- `main-worker`: the worker image's entry point.
- `local-stack`: the API and the worker in one process, signalling in memory, for a developer's machine.
