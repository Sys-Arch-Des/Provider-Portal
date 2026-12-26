-- "2.4 Add a property" asks for name, street, district and city only (issue #124).
-- District is new and optional; postcode and phone are no longer required.
ALTER TABLE branch ADD COLUMN district varchar(100);
ALTER TABLE branch ALTER COLUMN postcode DROP NOT NULL;
ALTER TABLE branch ALTER COLUMN phone DROP NOT NULL;
