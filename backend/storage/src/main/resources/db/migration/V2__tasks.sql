-- Tasks replace conversations: what was said in a conversation becomes the log of a task's agent,
-- and its files give way to the task's sandbox. Nothing is carried over.

DROP TABLE jobs, files, messages, conversations;

-- Something meant to produce a commit or a few, in the repositories its description names
CREATE TABLE tasks (
  id uuid PRIMARY KEY,
  -- The IAP subject of whoever created it, who alone sees it
  owner text NOT NULL,
  title text NOT NULL,
  description text NOT NULL,
  -- The branch the task's work is published to, in each of its repositories
  branch text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX tasks_by_owner ON tasks (owner, updated_at DESC);

-- The repositories a task works on, as `owner/name` on GitHub, and the pull request its work was
-- published as, once it was
CREATE TABLE task_repositories (
  task_id uuid NOT NULL REFERENCES tasks ON DELETE CASCADE,
  position integer NOT NULL,
  repository text NOT NULL,
  pull_request_url text,
  PRIMARY KEY (task_id, repository)
);

-- The agent's log, in the shape of OpenAI's chat completions API, in the order it was written: the
-- task's description and any feedback on it, what the model said, and what its tools answered
CREATE TABLE messages (
  id bigserial PRIMARY KEY,
  task_id uuid NOT NULL REFERENCES tasks ON DELETE CASCADE,
  role text NOT NULL CHECK (role IN ('user', 'assistant', 'tool')),
  content text,
  -- An assistant's calls of tools, as the API gives them
  tool_calls jsonb,
  -- Which call a tool's message answers
  tool_call_id text,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX messages_by_task ON messages (task_id, id);

-- Running a task: the worker claims a queued job, holds it while its lease is renewed, and saves
-- what the agent does as it goes, so another worker can carry on
CREATE TABLE jobs (
  id bigserial PRIMARY KEY,
  task_id uuid NOT NULL REFERENCES tasks ON DELETE CASCADE,
  state text NOT NULL CHECK (state IN ('queued', 'running', 'done', 'failed', 'cancelled')),
  -- Which claim of the job holds it, so a worker that lost it can't write anymore
  claim uuid,
  lease_until timestamptz,
  attempts integer NOT NULL DEFAULT 0,
  -- The answer being written, until it's saved as a message
  partial text,
  error text,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);

-- A task is run by one job at a time
CREATE UNIQUE INDEX jobs_active_by_task ON jobs (task_id) WHERE state IN ('queued', 'running');

CREATE INDEX jobs_claimable ON jobs (id) WHERE state IN ('queued', 'running');
