package com.roomscanner.pp.account;

import java.security.SecureRandom;
import java.util.Base64;

/** Fresh token keys for each test run; no key is stored in the repository. */
final class TestKeys {
    private TestKeys() {}

    static String random() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }
}
