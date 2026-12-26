-- Why someone changed the label of a mod, in their own words.
ALTER TABLE mods ADD COLUMN label_note VARCHAR(200) NOT NULL DEFAULT '';
