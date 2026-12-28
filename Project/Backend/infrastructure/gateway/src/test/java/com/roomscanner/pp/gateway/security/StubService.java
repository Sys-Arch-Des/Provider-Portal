package com.roomscanner.pp.gateway.security;

import io.netty.handler.codec.http.HttpHeaders;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/** Stands in for a service behind the gateway: records what reaches it and gives every request the same answer. */
final class StubService {

    record Received(String path, HttpHeaders headers, int bodyLength) {
    }

    private record Answer(Duration delay, int status, String body) {
    }

    private final List<Received> received = new CopyOnWriteArrayList<>();
    private volatile Answer answer = new Answer(Duration.ZERO, 200, "{}");
    private final DisposableServer server = HttpServer.create().host("127.0.0.1").port(0)
            .handle((request, response) -> request.receive().aggregate().asByteArray().defaultIfEmpty(new byte[0]).flatMap(body -> {
                received.add(new Received(request.fullPath(), request.requestHeaders().copy(), body.length));
                Answer now = answer;
                // closes each connection, or the gateway could still reach a stopped stub over an open one
                return Mono.delay(now.delay()).then(response.keepAlive(false).status(now.status())
                        .header("Content-Type", "application/json").sendString(Mono.just(now.body())).then());
            })).bindNow();

    String uri() {
        return "http://127.0.0.1:" + server.port();
    }

    int port() {
        return server.port();
    }

    List<Received> received() {
        return received;
    }

    /** Sets the answer for the requests that follow and forgets the ones received so far. */
    void answer(int status, String body) {
        answerAfter(Duration.ZERO, status, body);
    }

    void answerAfter(Duration delay, int status, String body) {
        received.clear();
        answer = new Answer(delay, status, body);
    }

    void stop() {
        server.disposeNow();
    }
}
