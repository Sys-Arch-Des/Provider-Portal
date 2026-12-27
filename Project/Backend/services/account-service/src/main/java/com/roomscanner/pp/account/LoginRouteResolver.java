package com.roomscanner.pp.account;

import java.util.Optional;
import java.util.UUID;

interface LoginRouteResolver {
    Optional<Route> resolve(Identifier identifier);

    enum IdentifierType { EMAIL, PHONE }

    record Identifier(IdentifierType type, String value) {}

    record Route(UUID accountId, String destinationRef) {}
}
