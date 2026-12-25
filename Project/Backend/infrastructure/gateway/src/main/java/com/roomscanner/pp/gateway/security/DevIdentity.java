package com.roomscanner.pp.gateway.security;

import org.springframework.boot.autoconfigure.condition.AllNestedConditions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.NoneNestedConditions;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Profile;

/**
 * Whether the test provider replaces the token check. That needs both the {@code dev} profile and
 * {@code pp.gateway.dev-identity-enabled=true}, because either one alone could reach a shared machine by mistake and
 * open every route. {@link On} and {@link Off} are opposites, so exactly one of the two filters runs.
 */
final class DevIdentity {

    private DevIdentity() {
    }

    static class On extends AllNestedConditions {

        On() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @Profile("dev")
        static class DevProfile {
        }

        @ConditionalOnProperty(name = "pp.gateway.dev-identity-enabled", havingValue = "true")
        static class SwitchedOn {
        }
    }

    static class Off extends NoneNestedConditions {

        Off() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @Conditional(On.class)
        static class SwitchedOn {
        }
    }
}
