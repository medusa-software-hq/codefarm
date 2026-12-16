-- Gen2's domain records. The links between them carry the order: there is no global sequence and
-- no stage column, as the stage a person sees is derived from these records.

-- People, by the email they sign in with; cycles and API keys name their owner here
CREATE TABLE persons (
    id         uuid PRIMARY KEY,
    email      text        NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now()
);

-- A person's cycles form a sequence: the past ones, the current one, and drafts of those to come
CREATE TABLE cycles (
    id         uuid PRIMARY KEY,
    owner_id   uuid        NOT NULL REFERENCES persons,
    position   integer     NOT NULL,
    state      text        NOT NULL CHECK (state IN ('past', 'stopped', 'running', 'done', 'draft')),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (owner_id, position)
);

-- One current cycle per person
CREATE UNIQUE INDEX cycles_one_current ON cycles (owner_id)
    WHERE state IN ('stopped', 'running', 'done');

CREATE TABLE tasks (
    id         uuid PRIMARY KEY,
    cycle_id   uuid        NOT NULL REFERENCES cycles ON DELETE CASCADE,
    title      text        NOT NULL,
    spec       text        NOT NULL,
    branch     text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX tasks_cycle ON tasks (cycle_id);

-- One edge of a cycle's task graph: task_id waits until depends_on_id is published
CREATE TABLE task_dependencies (
    task_id       uuid NOT NULL REFERENCES tasks ON DELETE CASCADE,
    depends_on_id uuid NOT NULL REFERENCES tasks ON DELETE CASCADE,
    PRIMARY KEY (task_id, depends_on_id),
    CHECK (task_id <> depends_on_id)
);

CREATE INDEX task_dependencies_depends_on ON task_dependencies (depends_on_id);

-- The global list of GitHub repositories Codefarm's token reaches, as owner/name. A repository
-- taken off the list stays, as tasks that worked on it name it, and comes back if it's listed again
CREATE TABLE repositories (
    id         uuid PRIMARY KEY,
    name       text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    removed_at timestamptz
);

CREATE UNIQUE INDEX repositories_name ON repositories (lower(name));

-- A task's repositories, in order, each with the task's pull request there once the agent opens it
CREATE TABLE task_repositories (
    task_id            uuid    NOT NULL REFERENCES tasks ON DELETE CASCADE,
    repository_id      uuid    NOT NULL REFERENCES repositories,
    position           integer NOT NULL,
    pr_number          integer,
    pr_title           text,
    pr_description     text,
    last_pushed_commit text,
    published_at       timestamptz,
    PRIMARY KEY (task_id, repository_id),
    UNIQUE (task_id, position),
    CHECK (pr_number IS NOT NULL OR published_at IS NULL),
    CHECK ((pr_number IS NULL) = (pr_title IS NULL) AND (pr_number IS NULL) = (pr_description IS NULL))
);

CREATE INDEX task_repositories_repository ON task_repositories (repository_id);

-- The latest CI state of a commit Codefarm pushed, as GitHub reported it
CREATE TABLE commit_ci_states (
    repository_id uuid        NOT NULL REFERENCES repositories,
    commit        text        NOT NULL,
    state         text        NOT NULL CHECK (state IN ('pending', 'success', 'failure')),
    details       jsonb       NOT NULL DEFAULT '{}',
    updated_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (repository_id, commit)
);

-- One bounded loop of model calls and tool calls. Its owner (an attempt, an inquiry or an AI
-- review round) links to it; the run has no backlink
CREATE TABLE runs (
    id                   uuid PRIMARY KEY,
    workspace_generation integer,
    created_at           timestamptz NOT NULL DEFAULT now()
);

-- What a run's model produced, its tool calls and their outputs, saved as they are produced
CREATE TABLE run_items (
    run_id     uuid        NOT NULL REFERENCES runs ON DELETE CASCADE,
    index      integer     NOT NULL,
    item       jsonb       NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (run_id, index)
);

-- One try at a task. It is pending until it submits, and then holds its revision: the summary,
-- whether CI had passed, and its commits in revision_commits
CREATE TABLE attempts (
    id                              uuid PRIMARY KEY,
    task_id                         uuid        NOT NULL REFERENCES tasks ON DELETE CASCADE,
    run_id                          uuid        NOT NULL UNIQUE REFERENCES runs,
    triggered_by_ai_review_round_id uuid UNIQUE,
    triggered_by_human_review_id    uuid UNIQUE,
    started_at                      timestamptz NOT NULL DEFAULT now(),
    submitted_at                    timestamptz,
    revision_number                 integer,
    summary                         text,
    ci_passed                       boolean,
    CHECK (num_nonnulls(triggered_by_ai_review_round_id, triggered_by_human_review_id) <= 1),
    CHECK (num_nulls(submitted_at, revision_number, summary, ci_passed) IN (0, 4)),
    UNIQUE (task_id, revision_number)
);

-- One initial attempt per task
CREATE UNIQUE INDEX attempts_one_initial ON attempts (task_id)
    WHERE triggered_by_ai_review_round_id IS NULL AND triggered_by_human_review_id IS NULL;

-- One pending attempt per task
CREATE UNIQUE INDEX attempts_one_pending ON attempts (task_id) WHERE submitted_at IS NULL;

-- A submitted attempt's commit in each of its task's repositories
CREATE TABLE revision_commits (
    attempt_id    uuid NOT NULL REFERENCES attempts ON DELETE CASCADE,
    repository_id uuid NOT NULL REFERENCES repositories,
    commit        text NOT NULL,
    PRIMARY KEY (attempt_id, repository_id)
);

-- The AI's review of a submitted attempt, on its way to the first human review
CREATE TABLE ai_review_rounds (
    id                 uuid PRIMARY KEY,
    subject_attempt_id uuid        NOT NULL UNIQUE REFERENCES attempts ON DELETE CASCADE,
    run_id             uuid        NOT NULL UNIQUE REFERENCES runs,
    verdict            text CHECK (verdict IN ('approved', 'changes_requested')),
    feedback           text,
    started_at         timestamptz NOT NULL DEFAULT now(),
    decided_at         timestamptz,
    CHECK ((verdict IS NULL) = (decided_at IS NULL)),
    CHECK ((verdict = 'changes_requested') = (feedback IS NOT NULL))
);

-- A person's review of an attempt, written only when they decide
CREATE TABLE human_reviews (
    id                 uuid PRIMARY KEY,
    subject_attempt_id uuid        NOT NULL UNIQUE REFERENCES attempts ON DELETE CASCADE,
    verdict            text        NOT NULL CHECK (verdict IN ('approved', 'changes_requested')),
    feedback           text,
    decided_at         timestamptz NOT NULL DEFAULT now(),
    CHECK ((verdict = 'changes_requested') = (feedback IS NOT NULL))
);

ALTER TABLE attempts
    ADD FOREIGN KEY (triggered_by_ai_review_round_id) REFERENCES ai_review_rounds ON DELETE CASCADE,
    ADD FOREIGN KEY (triggered_by_human_review_id) REFERENCES human_reviews ON DELETE CASCADE;

-- A question a person asks during human review, answered by an implementer run in answer mode
CREATE TABLE inquiries (
    id                 uuid PRIMARY KEY,
    subject_attempt_id uuid        NOT NULL REFERENCES attempts ON DELETE CASCADE,
    position           integer     NOT NULL,
    question           text        NOT NULL,
    run_id             uuid        NOT NULL UNIQUE REFERENCES runs,
    answer             text,
    asked_at           timestamptz NOT NULL DEFAULT now(),
    answered_at        timestamptz,
    UNIQUE (subject_attempt_id, position),
    CHECK ((answer IS NULL) = (answered_at IS NULL))
);

-- One open inquiry per attempt
CREATE UNIQUE INDEX inquiries_one_open ON inquiries (subject_attempt_id) WHERE answer IS NULL;

-- The link to the external VM a task's agent works in; a new generation follows a reset
CREATE TABLE workspaces (
    id           uuid PRIMARY KEY,
    task_id      uuid        NOT NULL UNIQUE REFERENCES tasks ON DELETE CASCADE,
    generation   integer     NOT NULL,
    provider     text        NOT NULL,
    external_ref text        NOT NULL,
    state        text        NOT NULL CHECK (state IN ('live', 'collected')),
    updated_at   timestamptz NOT NULL DEFAULT now()
);

-- All background work. Knows nothing about the domain: the description names its entity, with no
-- foreign key. A job is created in the same transaction as the fact that needs it, and finished in
-- the same transaction as its result
CREATE TABLE jobs (
    id          uuid PRIMARY KEY,
    description jsonb       NOT NULL,
    claim       uuid,
    lease_until timestamptz,
    tries       integer     NOT NULL DEFAULT 0,
    retry_at    timestamptz,
    last_error  text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    CHECK ((claim IS NULL) = (lease_until IS NULL))
);

-- What claiming scans: the unfinished jobs, oldest first
CREATE INDEX jobs_unfinished ON jobs (created_at) WHERE finished_at IS NULL;

-- Keys people call the API with from programs; only a hash of each is kept
CREATE TABLE api_keys (
    id           uuid PRIMARY KEY,
    owner_id     uuid        NOT NULL REFERENCES persons,
    name         text        NOT NULL,
    key_hash     bytea       NOT NULL UNIQUE,
    key_prefix   text        NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    last_used_at timestamptz
);

CREATE INDEX api_keys_owner ON api_keys (owner_id);
