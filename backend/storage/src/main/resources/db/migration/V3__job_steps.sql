-- What a running job is doing besides asking the model, e.g. starting its sandbox, for the person
-- to watch
ALTER TABLE jobs ADD COLUMN step text;
