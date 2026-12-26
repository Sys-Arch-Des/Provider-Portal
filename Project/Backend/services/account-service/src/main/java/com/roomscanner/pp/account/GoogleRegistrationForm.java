package com.roomscanner.pp.account;

import java.util.ArrayList;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;

import com.roomscanner.pp.account.RegistrationFailure.FieldError;

/** What Google cannot tell us. The email is not a field here, because it comes from the verified Google account. */
record GoogleRegistrationForm(String registrationToken, Details details) {
    private static final Set<String> FIELDS = Set.of(
            "registrationToken", "companyName", "address", "countryOfResidence", "phone");

    record Details(String companyName, String address, String countryOfResidence, String phone) {}

    static GoogleRegistrationForm parse(JsonNode body) {
        var errors = new ArrayList<FieldError>();
        RegistrationForm.requireOnly(FIELDS, body, errors);
        var details = new Details(RegistrationForm.companyName(body, errors), RegistrationForm.address(body, errors),
                RegistrationForm.country(body, errors), RegistrationForm.phone(body, errors));
        if (!errors.isEmpty()) throw RegistrationFailure.validation(errors);
        return new GoogleRegistrationForm(body.path("registrationToken").asText(), details);
    }
}
