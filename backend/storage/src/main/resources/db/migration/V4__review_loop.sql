-- A task's work is submitted by its agent, optionally reviewed, by an AI and then by its person,
-- and then published. Each step is a job of its own, with a log of its own.

-- What the task is doing: its agent works on it, an AI or its person reviews the work submitted,
-- the work is being published, or it was
ALTER TABLE tasks
  ADD COLUMN ai_review boolean NOT NULL DEFAULT false,
  ADD COLUMN human_review boolean NOT NULL DEFAULT false,
  ADD COLUMN stage text NOT NULL DEFAULT 'work'
    CHECK (stage IN ('work', 'ai_review', 'human_review', 'publish', 'published'));

ALTER TABLE tasks ALTER COLUMN ai_review DROP DEFAULT, ALTER COLUMN human_review DROP DEFAULT,
  ALTER COLUMN stage DROP DEFAULT;

-- What the agent submitted in a repository, to be published as its pull request's title and
-- description
ALTER TABLE task_repositories
  ADD COLUMN title text,
  ADD COLUMN description text;

-- What a job does: the agent works, an AI reviews the work, or the worker publishes it. A job of
-- work says whether its agent submitted anything; a review, what it concluded.
ALTER TABLE jobs
  ADD COLUMN kind text NOT NULL DEFAULT 'work' CHECK (kind IN ('work', 'review', 'publish')),
  ADD COLUMN submitted boolean NOT NULL DEFAULT false,
  ADD COLUMN approved boolean,
  ADD COLUMN feedback text;

ALTER TABLE jobs ALTER COLUMN kind DROP DEFAULT;

-- Each message is of the job whose log it's in: a run of the agent, from the description or the
-- feedback that started it, or a review
ALTER TABLE messages ADD COLUMN job_id bigint REFERENCES jobs ON DELETE CASCADE;

-- Each message so far was written with, or after, the job that ran it
UPDATE messages m SET job_id = (
  SELECT max(j.id) FROM jobs j WHERE j.task_id = m.task_id AND j.created_at <= m.created_at
);

DELETE FROM messages WHERE job_id IS NULL;

ALTER TABLE messages ALTER COLUMN job_id SET NOT NULL;

DROP INDEX messages_by_task;

ALTER TABLE messages DROP COLUMN task_id;

CREATE INDEX messages_by_job ON messages (job_id, id);
