package com.roomscanner.pp.account;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Stops the service from starting with mail settings that would send the mail password unencrypted. */
@Component
final class SmtpSettingsCheck {
    SmtpSettingsCheck(@Value("${spring.mail.username}") String username,
                      @Value("${spring.mail.password}") String password,
                      @Value("${spring.mail.properties.mail.smtp.starttls.required}") String startTls) {
        // The mail library reads every value other than "true" as false, without a warning.
        boolean encrypted = "true".equalsIgnoreCase(startTls);
        if (!encrypted && !startTls.isEmpty() && !"false".equalsIgnoreCase(startTls)) {
            throw new IllegalArgumentException("ACCOUNT_SMTP_STARTTLS must be true or false");
        }
        if (!encrypted && !(username.isEmpty() && password.isEmpty())) {
            throw new IllegalArgumentException(
                    "ACCOUNT_SMTP_STARTTLS must be true when a mail user name or password is set");
        }
    }
}
