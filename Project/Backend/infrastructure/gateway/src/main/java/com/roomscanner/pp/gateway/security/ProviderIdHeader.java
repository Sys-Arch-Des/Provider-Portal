package com.roomscanner.pp.gateway.security;

/** The header the gateway uses to tell services which provider a request is for (set after login, never by the client). */
final class ProviderIdHeader {

    static final String NAME = "X-Provider-Id";

    private ProviderIdHeader() {
    }
}
