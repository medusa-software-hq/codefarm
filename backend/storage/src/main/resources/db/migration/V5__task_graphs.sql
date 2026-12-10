-- Tasks form a graph: a task can depend on others, and waits for their work to be published before
-- its agent starts, building on it

CREATE TABLE task_dependencies (
  task_id uuid NOT NULL REFERENCES tasks ON DELETE CASCADE,
  depends_on uuid NOT NULL REFERENCES tasks ON DELETE CASCADE,
  PRIMARY KEY (task_id, depends_on)
);

CREATE INDEX task_dependencies_by_dependency ON task_dependencies (depends_on);

-- A task waits for the tasks it depends on before its agent works on it
ALTER TABLE tasks DROP CONSTRAINT tasks_stage_check;

ALTER TABLE tasks ADD CONSTRAINT tasks_stage_check
  CHECK (stage IN ('waiting', 'work', 'ai_review', 'human_review', 'publish', 'published'));
