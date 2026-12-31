package com.roomscanner.pp.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.cert.CertPathBuilderException;

import javax.net.ssl.SSLHandshakeException;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.mail.MailSenderAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Sends with the mail settings of application.yml to real mail servers. */
@Testcontainers
class SmtpSettingsTest {
    private static final String IMAGE = "axllent/mailpit:v1.35.1";
    private static final int SMTP = 1025;
    private static final int INBOX = 8025;

    /** Like a real mail provider: no email without encryption and a sign-in. */
    @Container
    static final GenericContainer<?> PROVIDER = new GenericContainer<>(IMAGE).withExposedPorts(SMTP, INBOX)
            .withEnv("MP_SMTP_AUTH", "mail-user:mail-key")
            .withEnv("MP_SMTP_TLS_CERT", "sans:localhost")
            .withEnv("MP_SMTP_TLS_KEY", "sans:localhost")
            .withEnv("MP_SMTP_REQUIRE_STARTTLS", "true");

    /** Like PROVIDER, but its certificate is for another server. */
    @Container
    static final GenericContainer<?> OTHER_NAME = new GenericContainer<>(IMAGE).withExposedPorts(SMTP, INBOX)
            .withEnv("MP_SMTP_AUTH", "mail-user:mail-key")
            .withEnv("MP_SMTP_TLS_CERT", "sans:other.example.test")
            .withEnv("MP_SMTP_TLS_KEY", "sans:other.example.test")
            .withEnv("MP_SMTP_REQUIRE_STARTTLS", "true");

    /** Like MailHog: no encryption, and a sign-in is possible but not needed. */
    @Container
    static final GenericContainer<?> LOCAL = new GenericContainer<>(IMAGE).withExposedPorts(SMTP, INBOX)
            .withEnv("MP_SMTP_AUTH_ACCEPT_ANY", "true")
            .withEnv("MP_SMTP_AUTH_ALLOW_INSECURE", "true");

    @BeforeEach
    void emptyInboxes() {
        inbox(PROVIDER).delete().uri("/api/v1/messages").retrieve().toBodilessEntity();
        inbox(LOCAL).delete().uri("/api/v1/messages").retrieve().toBodilessEntity();
    }

    @Test
    void signsInOverAnEncryptedConnection() {
        service(PROVIDER).withPropertyValues("ACCOUNT_SMTP_USERNAME=mail-user", "ACCOUNT_SMTP_PASSWORD=mail-key",
                "ACCOUNT_SMTP_STARTTLS=true", "spring.mail.properties[mail.smtp.ssl.trust]=localhost")
                .run(context -> context.getBean(JavaMailSender.class).send(mail()));
        assertThat(received(PROVIDER)).isEqualTo(1);
    }

    @Test
    void aWrongPasswordIsRefused() {
        service(PROVIDER).withPropertyValues("ACCOUNT_SMTP_USERNAME=mail-user", "ACCOUNT_SMTP_PASSWORD=another-key",
                "ACCOUNT_SMTP_STARTTLS=true", "spring.mail.properties[mail.smtp.ssl.trust]=localhost")
                .run(context -> assertThatThrownBy(() -> context.getBean(JavaMailSender.class).send(mail()))
                        .isInstanceOf(MailAuthenticationException.class));
        assertThat(received(PROVIDER)).isZero();
    }

    @Test
    void aCertificateNobodyVouchesForIsRefused() {
        service(PROVIDER).withPropertyValues("ACCOUNT_SMTP_USERNAME=mail-user", "ACCOUNT_SMTP_PASSWORD=mail-key",
                "ACCOUNT_SMTP_STARTTLS=true")
                .run(context -> assertThatThrownBy(() -> context.getBean(JavaMailSender.class).send(mail()))
                        .hasRootCauseInstanceOf(CertPathBuilderException.class)
                        .hasStackTraceContaining(SSLHandshakeException.class.getName()));
        assertThat(received(PROVIDER)).isZero();
    }

    @Test
    void aCertificateForAnotherServerIsRefused() {
        // The issuer is trusted here, so only the name is wrong.
        service(OTHER_NAME).withPropertyValues("ACCOUNT_SMTP_USERNAME=mail-user", "ACCOUNT_SMTP_PASSWORD=mail-key",
                "ACCOUNT_SMTP_STARTTLS=true", "spring.mail.properties[mail.smtp.ssl.trust]=localhost")
                .run(context -> assertThatThrownBy(() -> context.getBean(JavaMailSender.class).send(mail()))
                        .isInstanceOf(MailSendException.class));
        assertThat(received(OTHER_NAME)).isZero();
    }

    @Test
    void nothingIsSentWhenTheServerOffersNoEncryption() {
        service(LOCAL).withPropertyValues("ACCOUNT_SMTP_USERNAME=mail-user", "ACCOUNT_SMTP_PASSWORD=mail-key",
                "ACCOUNT_SMTP_STARTTLS=true")
                .run(context -> assertThatThrownBy(() -> context.getBean(JavaMailSender.class).send(mail()))
                        .isInstanceOf(MailSendException.class).hasMessageContaining("STARTTLS is required"));
        assertThat(received(LOCAL)).isZero();
    }

    @Test
    void aLocalMailCatcherNeedsNoSignInOrEncryption() {
        service(LOCAL).run(context -> context.getBean(JavaMailSender.class).send(mail()));
        assertThat(received(LOCAL)).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource(textBlock = """
            mail-user, mail-key, false
            mail-user, mail-key, ''
            mail-user, '',       false
            '',        mail-key, false
            """)
    void aSignInWithoutEncryptionStopsTheServiceFromStarting(String username, String password, String startTls) {
        service(LOCAL).withPropertyValues("ACCOUNT_SMTP_USERNAME=" + username, "ACCOUNT_SMTP_PASSWORD=" + password,
                "ACCOUNT_SMTP_STARTTLS=" + startTls)
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessage("ACCOUNT_SMTP_STARTTLS must be true when a mail user name or password is set"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"yes", "on", "1", "true;"})
    void anEncryptionSettingOtherThanTrueOrFalseStopsTheServiceFromStarting(String startTls) {
        service(LOCAL).withPropertyValues("ACCOUNT_SMTP_STARTTLS=" + startTls)
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessage("ACCOUNT_SMTP_STARTTLS must be true or false"));
    }

    private static ApplicationContextRunner service(GenericContainer<?> server) {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(MailSenderAutoConfiguration.class))
                .withUserConfiguration(SmtpSettingsCheck.class)
                .withPropertyValues("ACCOUNT_SMTP_HOST=" + server.getHost(),
                        "ACCOUNT_SMTP_PORT=" + server.getMappedPort(SMTP));
    }

    private static SimpleMailMessage mail() {
        var mail = new SimpleMailMessage();
        mail.setFrom("noreply@example.test");
        mail.setTo("host@example.test");
        mail.setSubject("Activate your Provider Portal account");
        mail.setText("Open this link");
        return mail;
    }

    private static int received(GenericContainer<?> server) {
        return inbox(server).get().uri("/api/v1/messages").retrieve()
                .body(JsonNode.class).path("total").asInt();
    }

    private static RestClient inbox(GenericContainer<?> server) {
        return RestClient.create("http://" + server.getHost() + ":" + server.getMappedPort(INBOX));
    }
}
