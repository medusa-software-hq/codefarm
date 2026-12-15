# Codefarm

Codefarm's application code, second generation. Its infrastructure is in [codefarm-gen2-infra](https://github.com/medusa-software-hq/codefarm-gen2-infra).

Changes are proposed as pull requests and checked there.

## Local development

Run the service, then the frontend, and open the URL Vite prints:

```sh
task gradle:runService
task frontend:dev
```

The frontend's dev server stands in for the Gateway, forwarding `/api/*` to the service on port 8080.

## How it works

Codefarm is served at `https://app.codefarm-gen2.internal.medusa.software`, behind IAP, through the organization's shared Gateway. Paths under `/api/` go to the service; everything else goes to the frontend.

The API is RPC, not REST: each method is a path of its own, like `/api/sayHello`, with no IDs in it, called with its arguments as a JSON body and answering with JSON. Every method is called by `POST`. `QUERY` would suit the methods that only read, but Google's load balancer doesn't pass it on.

- The **service** (`backend/main-all`) answers the API and, later, runs the background work, in one process. It's an image of its own, built with Jib.
- The **frontend** (`frontend`) is a React app built with Vite, served by nginx from an image of its own.

## Deployment

Each push to `trunk/gen2` is checked, then deployed by [the Deploy workflow](.github/workflows/deploy.yml), as `deployer@` of gen2's production project, which codefarm-gen2-infra declares. It pushes both images to gen2's Artifact Registry, pins them by digest in the manifests under `deploy/`, applies those with Kustomize in the `codefarm-gen2-production` namespace, and waits for the rollout. What runs in the namespace (Deployments, Services, the HTTPRoute and its IAP and health-check policies) is declared here; codefarm-gen2-infra and organization-infra provision what lasts around it.

## Modules

A folder under `backend` is either a module, with `src`, or a group of modules, never both.

The modules follow the [gen2 blueprint](https://claude.ai/artifact/BTvhTwHDTrrLYnKGZdwsEg): controllers and job handlers call services, and services call stores. Each layer is a module, so the build enforces the boundaries.

- `common`: logging and reading settings from the environment, shared by the entry points.
- `core`: words every module may use, with no layer's shape: IDs, states, verdicts, job descriptions (`WorkJob`) and run items (`RunItem`).
- `storage`: the database, its Flyway migrations and the stores over it. It's the only module that knows jOOQ, whose code is generated from the migrations applied to an embedded PostgreSQL (`./gradlew :backend:storage:generateJooq`, run by every build that needs it). Only it can open a `Transaction`; services pass theirs down to stores.
- `channel`: hints that something changed, which carry no data: the `ChangeHerald` and `ChangeLookout` that readers watch, and the `JobBell` that wakes the worker. In one process they live in memory.
- `api`: HTTP, authentication, requests and responses, and outcomes mapped to status codes, started explicitly by its starter.
- `main-all`: the API and the worker in one process, its entry point in the cluster, and its image.
