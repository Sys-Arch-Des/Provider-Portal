package com.roomscanner.pp.account;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;

import com.roomscanner.pp.account.RegistrationFailure.FieldError;

record RegistrationForm(String companyName, String address, String countryOfResidence,
                        String email, String phone, String password) {
    private static final Set<String> FIELDS = Set.of(
            "companyName", "address", "countryOfResidence", "email", "phone", "password", "confirmPassword");
    private static final Pattern UPPERCASE = Pattern.compile("\\p{Lu}");
    private static final Pattern DIGIT = Pattern.compile("\\p{Nd}");
    private static final Pattern SPECIAL = Pattern.compile("[\\p{P}\\p{S}]");

    static RegistrationForm parse(JsonNode body) {
        var errors = new ArrayList<FieldError>();
        requireOnly(FIELDS, body, errors);
        String companyName = companyName(body, errors);
        String address = address(body, errors);
        String country = country(body, errors);
        String email = AccountIdentifiers.normalizeEmail(
                text(body, "email", AccountIdentifiers.MAX_EMAIL_LENGTH, true, errors));
        String phone = phone(body, errors);
        String password = text(body, "password", AccountPasswords.MAX_LENGTH, false, errors);
        String confirmation = text(body, "confirmPassword", AccountPasswords.MAX_LENGTH, false, errors);

        if (!email.isEmpty() && !AccountIdentifiers.validEmail(email)) {
            errors.add(new FieldError("email", "Enter an email with a valid local part and dotted domain."));
        }
        if (!password.isEmpty() && (password.codePointCount(0, password.length()) < 8
                || !UPPERCASE.matcher(password).find() || !DIGIT.matcher(password).find()
                || !SPECIAL.matcher(password).find())) {
            errors.add(new FieldError("password", "Use at least 8 characters with an uppercase letter, a digit, and a special character."));
        }
        if (!confirmation.isEmpty() && !confirmation.equals(password)) {
            errors.add(new FieldError("confirmPassword", "Passwords must match."));
        }
        if (!errors.isEmpty()) throw RegistrationFailure.validation(errors);
        return new RegistrationForm(companyName, address, country, email, phone, password);
    }

    // Shared with registration through Google, which has the same fields apart from the email and password.

    static void requireOnly(Set<String> fields, JsonNode body, List<FieldError> errors) {
        if (body == null || !body.isObject()) {
            throw RegistrationFailure.validation(List.of(new FieldError("body", "Send a registration object.")));
        }
        body.fieldNames().forEachRemaining(field -> {
            if (!fields.contains(field)) errors.add(new FieldError("body", "Unexpected registration field."));
        });
    }

    static String companyName(JsonNode body, List<FieldError> errors) {
        return text(body, "companyName", 255, true, errors);
    }

    static String address(JsonNode body, List<FieldError> errors) {
        return text(body, "address", 1000, true, errors);
    }

    static String country(JsonNode body, List<FieldError> errors) {
        String country = text(body, "countryOfResidence", 2, true, errors).toUpperCase(Locale.ROOT);
        if (!country.isEmpty() && !country.matches("[A-Z]{2}")) {
            errors.add(new FieldError("countryOfResidence", "Choose a country of residence from the list."));
        }
        return country;
    }

    static String phone(JsonNode body, List<FieldError> errors) {
        String phone = AccountIdentifiers.normalizePhone(
                text(body, "phone", AccountIdentifiers.MAX_PHONE_LENGTH, true, errors));
        if (!phone.isEmpty() && !AccountIdentifiers.validPhone(phone)) {
            errors.add(new FieldError("phone", "Enter a valid calling code and 1 to 12 digits in international format."));
        }
        return phone;
    }

    private static String text(JsonNode body, String field, int maximum, boolean trim, List<FieldError> errors) {
        JsonNode node = body.get(field);
        String value = node != null && node.isTextual() ? node.textValue() : "";
        if (trim) value = value.strip();
        if (value.isBlank() || value.length() > maximum || value.indexOf(0) >= 0) {
            errors.add(new FieldError(field, "Enter a value of at most " + maximum + " characters."));
            return "";
        }
        return value;
    }
}
