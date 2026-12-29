-- The organization's domain changed, and with it the emails people sign in with; their cycles and
-- API keys stay theirs, as they name their owner by ID
UPDATE persons
SET email = replace(email, '@medusa.software', '@medusa-labs.top')
WHERE email LIKE '%@medusa.software';
