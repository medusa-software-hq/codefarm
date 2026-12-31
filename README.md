# Codefarm

Codefarm's application code, third generation. Its infrastructure is in [codefarm-gen3-infra](https://github.com/medusa-software-hq/codefarm-gen3-infra).

Changes are proposed as pull requests and checked there.

## Local development

Run the service, then the frontend, and open the URL Vite prints:

```sh
task gradle:runService
task frontend:dev
```

`task gradle:runService` runs `:backend:local-stack:runLocal`: the API and the worker in one process, on port 8080, messaging in memory, over a PostgreSQL that starts empty each time, with `dev@localhost` (or `CODEFARM_LOCAL_USER_EMAIL`) as the one user, as there's no IAP. The frontend's dev server stands in for the Gateway, forwarding `/api/*` to it.

## How it works

Codefarm is served at `https://app.codefarm-gen3.internal.medusa-labs.top`, behind IAP, through the organization's shared Gateway. Paths under `/api/` go to the API; everything else goes to the frontend.

The API is RPC, not REST: each method is a path of its own, like `/api/sayHello`, with no IDs in it, called with its arguments as a JSON body (an `XRequest`) and answering with JSON (an `XResponse`). Every method is called by `POST`. `QUERY` would suit the methods that only read, but Google's load balancer doesn't pass it on. Errors are 4xx/5xx with `{"error": {"code": "…", "message": "…"}}`, where `code` is a stable string to switch on.

IAP signs people in, and the API tells them by the email in the token IAP signs for each request. It checks the signature, and that the token is for its own backend service, so a request that got around IAP can't claim to be anyone.

- The **API** (`backend/api`) answers the methods, and leaves heavy work to the worker.
- The **worker** (`backend/worker`) does the heavy work. For now, that's answering inquiries: questions asked on the page, each with a single answer, from a fake language model. They're temporary, to try the worker on.
- The **frontend** (`frontend`) is a React app built with Vite, served by nginx from an image of its own. It polls while an inquiry is unfinished.

The API and the worker each run from an image built with Jib, over a Neon PostgreSQL, whose password they read from Secret Manager as they start.

### Background work

The database tells what needs work: there's no table of jobs, but what needs work, like an inquiry, has its own lease and count of tries. Pub/Sub brings the work to a worker:

1. The API saves the inquiry, then publishes a job that names it to the topic `jobs`.
2. A worker with a free slot takes the job and leases the inquiry. Only then does it acknowledge the message. If someone else holds the lease, or the inquiry is finished, there's nothing to do.
3. It renews the lease while it works, and saves the result only if it still holds it. A failed try publishes another job, up to three tries. A worker that's stopped gives its work back.

A job can get lost, or its worker can crash, so workers also **reconcile**: they look for unfinished work that nobody holds, and publish jobs for it. One does so when Cloud Scheduler publishes to the topic `reconcile`, every hour, and each does as it starts, and again once a crashed worker's leases must have expired. To reconcile at once, run the Cloud Scheduler job `reconcile` by hand:

```sh
gcloud scheduler jobs run reconcile --project codefarm-gen3-p-bcb62e --location europe-central2
```

The fake model fails on questions with "fail" in them, and never answers those with "hang", to show how the worker copes.

### Database schema

The schema is written twice. The migrations in `backend/migration` are what production runs; once one has, add another instead of changing it. `backend/core/src/main/resources/schema.sql` is the current schema in one place, to read and to generate jOOQ's code from. A test in `migration` checks that they match.

## Deployment

Each push to `trunk/gen3` is checked, then deployed by [the Deploy workflow](.github/workflows/deploy.yml), as `deployer@` of gen3's production project, which organization-infra declares and codefarm-gen3-infra trusts this branch with. It pushes the images to gen3's Artifact Registry, pins them by digest in the manifests under `deploy/`, migrates the database in a Job, tells the API which backend service its IAP tokens must be for, applies those with Kustomize in the `codefarm-gen3-production` namespace, and waits for the rollout and for the Gateway to accept the route. The apply prunes: what `deploy/` no longer declares, among the objects it labels `app.kubernetes.io/part-of: codefarm-gen3`, is deleted.

GKE makes the API's backend service, so its ID is only known once the `api` Service is routed to. The deploy looks it up before applying, and stops there if there isn't exactly one. So a new environment's first deploy needs its Service and route applied by hand. If the backend service is ever made again, deploy again: until then the API refuses everyone.

## Modules

A folder under `backend` is either a module, with `src`, or a group of modules, never both.

- `gcp-support`: what any project needs on Google Cloud, knowing nothing of Codefarm: logs as Cloud Logging reads them, secrets, and a Pub/Sub client.
- `core`: the domain and its storage, which only it can see into; the messages the API and the worker exchange; and, in its `gcp` package, how those go through Pub/Sub and where the production database is.
- `migration`: the database's migrations, and an image that runs them with Flyway.
- `api`: HTTP for the frontend on Ktor: the user, requests and responses, started explicitly by its starter. Its `gcp` package is its image's entry point, which `local-stack` leaves alone.
- `worker`: background work, with no HTTP server. Its `gcp` package is its image's entry point.
- `local-helpers`: local stand-ins that tests and `local-stack` share: a PostgreSQL, and topics in memory. Never in an image.
- `local-stack`: the API and the worker in one process, for a developer's machine.
