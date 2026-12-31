-- M2-07b: activation emails are sent with no transaction open. Until this time the email belongs to one sender, so two
-- requests, or a request and the recovery job, do not send it twice. A sender that stops without a result loses it then.
ALTER TABLE activation_send ADD COLUMN sending_until timestamptz;
