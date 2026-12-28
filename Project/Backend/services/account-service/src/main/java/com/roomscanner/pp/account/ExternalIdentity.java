package com.roomscanner.pp.account;

/** Who an external provider says the user is. The subject never changes, unlike the email, so accounts are found by it. */
record ExternalIdentity(String issuer, String subject) {}
