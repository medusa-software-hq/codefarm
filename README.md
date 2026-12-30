# Codefarm

Codefarm's application code, third generation. Its infrastructure is in [codefarm-gen3-infra](https://github.com/medusa-software-hq/codefarm-gen3-infra).

Changes are proposed as pull requests and checked there.

## Local development

Run the service, then the frontend, and open the URL Vite prints:

```sh
task gradle:runService
task frontend:dev
```

`task gradle:runService` runs `:backend:local-stack:runLocal`: the backend on port 8080, with `dev@localhost` (or `CODEFARM_LOCAL_CALLER`) as the one caller, as there's no IAP. The frontend's dev server stands in for the Gateway, forwarding `/api/*` to it.

## How it works

Codefarm is served at `https://app.codefarm-gen3.internal.medusa-labs.top`, behind IAP, through the organization's shared Gateway. Paths under `/api/` go to the service; everything else goes to the frontend.

The API is RPC, not REST: each method is a path of its own, like `/api/sayHello`, with no IDs in it, called with its arguments as a JSON body (an `XRequest`) and answering with JSON (an `XResponse`). Every method is called by `POST`. `QUERY` would suit the methods that only read, but Google's load balancer doesn't pass it on. Errors are 4xx/5xx with `{"error": {"code": "…", "message": "…"}}`, where `code` is a stable string to switch on.

IAP signs people in, and the service tells them by the email IAP names.

- The **service** (`backend/main-primary`, image `primary`) answers the API. Its image is built with Jib.
- The **frontend** (`frontend`) is a React app built with Vite, served by nginx from an image of its own.

## Deployment

Each push to `trunk/gen3` is checked, then deployed by [the Deploy workflow](.github/workflows/deploy.yml), as `deployer@` of gen3's production project, which organization-infra declares and codefarm-gen3-infra trusts this branch with. It pushes both images to gen3's Artifact Registry, pins them by digest in the manifests under `deploy/`, applies those with Kustomize in the `codefarm-gen3-production` namespace, and waits for the rollout and for the Gateway to accept the route. The apply prunes: what `deploy/` no longer declares, among the objects it labels `app.kubernetes.io/part-of: codefarm-gen3`, is deleted.

## Modules

A folder under `backend` is either a module, with `src`, or a group of modules, never both.

- `core`: words every module may use, with no layer's shape, like the log context's keys.
- `gcp-support`: what the production entry point needs on Google Cloud: logs as Cloud Logging reads them. Only `main-primary` depends on it.
- `web-api`: HTTP for the frontend on Ktor: the caller, requests and responses, started explicitly by its starter.
- `main-primary`: the primary image's entry point.
- `local-stack`: the backend in one process, for a developer's machine.
