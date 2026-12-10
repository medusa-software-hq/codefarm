-- Work is organized in cycles: the person edits a cycle's graph of tasks, then runs it, which
-- freezes the graph until the cycle is done or stopped. For now each person has one cycle at a time.

CREATE TABLE cycles (
  id uuid PRIMARY KEY,
  -- The IAP subject of whoever owns it, who alone sees it
  owner text NOT NULL,
  -- Its graph is being edited, its tasks run, or they were all published
  state text NOT NULL CHECK (state IN ('editing', 'running', 'done')),
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX cycles_by_owner ON cycles (owner, created_at DESC);

-- The tasks so far go to a cycle of their owner's, running unless they were all published
INSERT INTO cycles (id, owner, state)
SELECT gen_random_uuid(), owner,
  CASE WHEN bool_and(stage = 'published') THEN 'done' ELSE 'running' END
FROM tasks GROUP BY owner;

ALTER TABLE tasks ADD COLUMN cycle_id uuid REFERENCES cycles ON DELETE CASCADE;

UPDATE tasks t SET cycle_id = (SELECT c.id FROM cycles c WHERE c.owner = t.owner);

ALTER TABLE tasks ALTER COLUMN cycle_id SET NOT NULL;

CREATE INDEX tasks_by_cycle ON tasks (cycle_id, created_at);

-- A task of a cycle being edited is a draft, which runs only once its cycle does
ALTER TABLE tasks DROP CONSTRAINT tasks_stage_check;

ALTER TABLE tasks ADD CONSTRAINT tasks_stage_check
  CHECK (stage IN ('draft', 'waiting', 'work', 'ai_review', 'human_review', 'publish', 'published'));
