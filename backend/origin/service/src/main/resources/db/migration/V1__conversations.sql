-- Conversations, what was said in them, the files their agent keeps, and the jobs that answer them

CREATE TABLE conversations (
  id uuid PRIMARY KEY,
  -- The IAP subject of whoever started it, who alone sees it
  owner text NOT NULL,
  title text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX conversations_by_owner ON conversations (owner, updated_at DESC);

-- In the shape of OpenAI's chat completions API, in the order they were said
CREATE TABLE messages (
  id bigserial PRIMARY KEY,
  conversation_id uuid NOT NULL REFERENCES conversations ON DELETE CASCADE,
  role text NOT NULL CHECK (role IN ('user', 'assistant', 'tool')),
  content text,
  -- An assistant's calls of tools, as the API gives them
  tool_calls jsonb,
  -- Which call a tool's message answers
  tool_call_id text,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX messages_by_conversation ON messages (conversation_id, id);

-- The agent's own files, one set a conversation, which its tools read and write
CREATE TABLE files (
  conversation_id uuid NOT NULL REFERENCES conversations ON DELETE CASCADE,
  path text NOT NULL,
  content text NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (conversation_id, path)
);

-- Answering a conversation's latest message: the worker claims a queued job, holds it while its
-- lease is renewed, and saves what the agent does as it goes, so another worker can carry on
CREATE TABLE jobs (
  id bigserial PRIMARY KEY,
  conversation_id uuid NOT NULL REFERENCES conversations ON DELETE CASCADE,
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

-- A conversation is answered by one job at a time
CREATE UNIQUE INDEX jobs_active_by_conversation ON jobs (conversation_id)
  WHERE state IN ('queued', 'running');

CREATE INDEX jobs_claimable ON jobs (id) WHERE state IN ('queued', 'running');
