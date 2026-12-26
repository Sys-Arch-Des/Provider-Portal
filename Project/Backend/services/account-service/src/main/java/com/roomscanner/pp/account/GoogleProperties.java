package com.roomscanner.pp.account;

import java.net.URI;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("account.google")
record GoogleProperties(String clientId, String clientSecret, String callbackUrl,
                        String authorizationUrl, String tokenUrl, String keysUrl) {
    static final String CALLBACK_PATH = "/api/v1/auth/google/callback";

    GoogleProperties {
        if (!callbackUrl.isBlank()) {
            URI callback = URI.create(callbackUrl);
            if (callback.getHost() == null || !List.of("https", "http").contains(callback.getScheme())
                    || !CALLBACK_PATH.equals(callback.getPath()) || callback.getRawQuery() != null
                    || callback.getRawFragment() != null || callback.getRawUserInfo() != null) {
                throw new IllegalArgumentException("Google callback URL must be an HTTP(S) URL ending in " + CALLBACK_PATH);
            }
        }
    }

    boolean configured() {
        return !clientId.isBlank() && !clientSecret.isBlank() && !callbackUrl.isBlank();
    }

    @Override
    public String toString() {
        return "GoogleProperties[clientId=" + clientId + ", clientSecret=<redacted>, callbackUrl=" + callbackUrl + "]";
    }
}
