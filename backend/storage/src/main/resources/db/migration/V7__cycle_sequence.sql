-- A person's cycles form a sequence: the past ones, the current one, which alone runs, and the
-- drafts of those to come, planned ahead.

ALTER TABLE cycles ADD COLUMN position integer;

UPDATE cycles c SET position = o.position
FROM (SELECT id, row_number() OVER (PARTITION BY owner ORDER BY created_at, id) AS position FROM cycles) o
WHERE o.id = c.id;

ALTER TABLE cycles ALTER COLUMN position SET NOT NULL;

ALTER TABLE cycles ADD CONSTRAINT cycles_position_unique UNIQUE (owner, position);

DROP INDEX cycles_by_owner;

-- The current cycle is being edited, runs, or is done; the cycles to come are drafts
ALTER TABLE cycles DROP CONSTRAINT cycles_state_check;

ALTER TABLE cycles ADD CONSTRAINT cycles_state_check
  CHECK (state IN ('past', 'editing', 'running', 'done', 'draft'));

-- The cycles before each person's latest are past
UPDATE cycles c SET state = 'past'
WHERE EXISTS (SELECT 1 FROM cycles l WHERE l.owner = c.owner AND l.position > c.position);

CREATE UNIQUE INDEX cycles_current_by_owner ON cycles (owner)
  WHERE state IN ('editing', 'running', 'done');
