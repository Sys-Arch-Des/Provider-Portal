package com.roomscanner.pp.account;

import java.util.Optional;
import java.util.UUID;

interface LoginRouteResolver {
    Optional<Route> resolve(Identifier identifier);

    /** Another route to try once after a shard rejected this one, or empty when the route was not out of date. */
    default Optional<Route> resolveAfterRejection(Identifier identifier, Route rejected) {
        return Optional.empty();
    }

    enum IdentifierType { EMAIL, PHONE }

    record Identifier(IdentifierType type, String value) {}

    record Route(UUID accountId, String destinationRef) {}
}
