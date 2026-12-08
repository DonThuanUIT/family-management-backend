-- Linked accounts remain authoritative; these nullable fields serve unlinked profiles only.
ALTER TABLE members ADD COLUMN phone_number VARCHAR(20), ADD COLUMN email VARCHAR(100);
