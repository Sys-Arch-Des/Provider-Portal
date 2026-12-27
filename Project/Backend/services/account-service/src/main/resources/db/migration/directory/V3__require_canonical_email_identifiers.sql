ALTER TABLE login_directory_entry
    ADD CONSTRAINT ck_login_directory_email_lowercase
        CHECK (identifier_type <> 'EMAIL' OR identifier_value = lower(identifier_value));
