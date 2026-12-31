-- Historical device is the last writer, not verifiably the creator.
ALTER TABLE entries ADD COLUMN creator_device TEXT;
