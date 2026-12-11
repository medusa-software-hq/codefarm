-- People call the API from programs with keys of their own, at the API's host, which IAP isn't on
-- for. A key acts as the person who made it.

CREATE TABLE api_keys (
  id uuid PRIMARY KEY,
  -- The IAP subject of whoever made it, whom it acts as, and who alone sees and revokes it
  owner text NOT NULL,
  -- Their email, as IAP named it when they made the key, which the logs name its requests by
  owner_email text NOT NULL,
  -- What the person called it, to tell their keys apart
  name text NOT NULL,
  -- SHA-256 of the whole key: the key itself is shown once, as it's made, and never kept
  hash bytea NOT NULL UNIQUE,
  -- The key's first characters, which the person recognizes it by
  prefix text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  -- When it was last used, to the minute
  last_used_at timestamptz
);

CREATE INDEX api_keys_by_owner ON api_keys (owner, created_at);
