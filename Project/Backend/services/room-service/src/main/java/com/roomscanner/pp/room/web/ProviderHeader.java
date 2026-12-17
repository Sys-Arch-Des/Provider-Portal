package com.roomscanner.pp.room.web;

/**
 * The caller's identity. In Sprint 1 the Gateway sets this header from a dev account (M2-02); in Sprint 2 its JWE
 * filter sets it from the token. The provider is never read from the body.
 */
public final class ProviderHeader {

    public static final String NAME = "X-Provider-Id";

    private ProviderHeader() {
    }
}
