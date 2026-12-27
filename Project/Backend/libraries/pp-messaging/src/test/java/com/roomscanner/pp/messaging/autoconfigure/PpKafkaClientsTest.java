package com.roomscanner.pp.messaging.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class PpKafkaClientsTest {

    @Test
    void aFailedSendLogsTheTopicButNeverTheKeyOrThePayload(CapturedOutput output) {
        KafkaProperties kafka = new KafkaProperties();
        kafka.setBootstrapServers(List.of("localhost:1")); // nothing listens here
        PpKafkaClients clients = new PpKafkaClients(kafka, null, Duration.ofMillis(200));
        try {
            catchThrowable(() -> clients.template().send("some.topic", "customer-9", "secret-payload").get());
        } finally {
            clients.destroy();
        }

        assertThat(output).contains("Exception thrown when sending a message").contains("some.topic");
        assertThat(output).doesNotContain("customer-9").doesNotContain("secret-payload");
    }
}
