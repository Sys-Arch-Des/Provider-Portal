package com.roomscanner.pp.messaging.requestreply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

class KafkaEnvelopeSenderTest {

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
    private final KafkaEnvelopeSender sender = new KafkaEnvelopeSender(template);

    @Test
    void sendsTheJsonUnderTheBusinessKey() throws Exception {
        when(template.send(eq("rs.pp.search.response"), eq("room-1"), any(String.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        sender.send("rs.pp.search.response", "room-1", "{\"a\":1}").get();

        verify(template).send("rs.pp.search.response", "room-1", "{\"a\":1}");
    }

    @Test
    void theFutureFailsWhenTheBrokerRefusesTheWrite() {
        CompletableFuture<SendResult<String, String>> refused = new CompletableFuture<>();
        refused.completeExceptionally(new IllegalStateException("broker down"));
        when(template.send(any(String.class), any(String.class), any(String.class))).thenReturn(refused);

        assertThatThrownBy(() -> sender.send("t", "k", "{}").get())
                .isInstanceOf(ExecutionException.class).hasMessageContaining("broker down");
        assertThat(refused).isCompletedExceptionally();
    }
}
