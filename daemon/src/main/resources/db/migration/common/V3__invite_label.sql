-- Who the invite is for, as written by the person who made it.
ALTER TABLE invites ADD COLUMN label VARCHAR(64) NOT NULL DEFAULT '';
