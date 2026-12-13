# Codefarm

Codefarm's application code, second generation. Its infrastructure is in [codefarm-gen2-infra](https://github.com/medusa-software-hq/codefarm-gen2-infra).

Changes are proposed as pull requests and checked there.

## Local development

Run the service, then the frontend, and open the URL Vite prints:

```sh
task gradle:runService
task frontend:dev
```

The frontend's dev server stands in for the Gateway, forwarding `/api/*` to the service's `/impl/api/*` on port 8080.

## How it works

Codefarm is served at `https://codefarm-gen2.internal.medusa.software`, behind IAP, through the organization's shared Gateway. Paths under `/api/` go to the service, under `/impl/api/`; everything else goes to the frontend.

- The **service** (`backend/service`) answers the API. It's an image of its own, built with Jib.
- The **frontend** (`frontend`) is a React app built with Vite, served by nginx from an image of its own.

## Modules

A folder under `backend` is either a module, with `src`, or a group of modules, never both.

- `common`: logging and reading settings from the environment, shared by the deployables.
- `service/app`: the service's code, started explicitly by its starter with everything it needs.
- `service/gke`: the service's entry point in the cluster, and its image.
