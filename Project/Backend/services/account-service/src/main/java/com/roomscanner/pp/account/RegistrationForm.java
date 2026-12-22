package com.roomscanner.pp.account;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat;

import com.roomscanner.pp.account.RegistrationFailure.FieldError;

record RegistrationForm(String companyName, String address, String countryOfResidence,
                        String email, String phone, String password) {
    private static final Set<String> FIELDS = Set.of(
            "companyName", "address", "countryOfResidence", "email", "phone", "password", "confirmPassword");
    private static final Pattern EMAIL = Pattern.compile("[a-z0-9_-]+@[a-z0-9_-]+(?:\\.[a-z0-9_-]+)+");
    private static final Pattern PHONE = Pattern.compile("\\+[1-9][0-9]{1,14}");
    private static final Pattern UPPERCASE = Pattern.compile("\\p{Lu}");
    private static final Pattern DIGIT = Pattern.compile("\\p{Nd}");
    private static final Pattern SPECIAL = Pattern.compile("[\\p{P}\\p{S}]");
    private static final PhoneNumberUtil PHONES = PhoneNumberUtil.getInstance();
    private static final Set<Integer> CALLING_CODES = PHONES.getSupportedCallingCodes();

    static RegistrationForm parse(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw RegistrationFailure.validation(List.of(new FieldError("body", "Send a registration object.")));
        }
        var errors = new ArrayList<FieldError>();
        body.fieldNames().forEachRemaining(field -> {
            if (!FIELDS.contains(field)) errors.add(new FieldError("body", "Unexpected registration field."));
        });
        String companyName = text(body, "companyName", 255, true, errors);
        String address = text(body, "address", 1000, true, errors);
        String country = text(body, "countryOfResidence", 2, true, errors).toUpperCase(Locale.ROOT);
        String email = text(body, "email", 254, true, errors).toLowerCase(Locale.ROOT);
        String phone = text(body, "phone", 16, true, errors);
        String normalisedPhone = phone.isEmpty() ? null : normalisePhone(phone);
        String password = text(body, "password", 256, false, errors);
        String confirmation = text(body, "confirmPassword", 256, false, errors);

        if (!country.isEmpty() && !country.matches("[A-Z]{2}")) {
            errors.add(new FieldError("countryOfResidence", "Choose a country of residence from the list."));
        }
        if (!email.isEmpty() && !EMAIL.matcher(email).matches()) {
            errors.add(new FieldError("email", "Enter an email with a valid local part and dotted domain."));
        }
        if (!phone.isEmpty() && (normalisedPhone == null || !validPhone(phone))) {
            errors.add(new FieldError("phone", "Enter a valid calling code and 1 to 12 digits in international format."));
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
        // The directory and the shard hold the same canonical number, so sign-in and the profile agree.
        return new RegistrationForm(companyName, address, country, email, normalisedPhone, password);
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

    /**
     * The canonical E.164 form: "+840914000001" becomes "+84914000001", because the 0 is Vietnam's national
     * trunk prefix and is not dialled after +84. Null when the number cannot be read.
     */
    static String normalisePhone(String phone) {
        if (!PHONE.matcher(phone).matches()) return null;
        try {
            return PHONES.format(PHONES.parse(phone, null), PhoneNumberFormat.E164);
        } catch (NumberParseException e) {
            return null;
        }
    }

    private static boolean validPhone(String phone) {
        if (!PHONE.matcher(phone).matches()) return false;
        for (int length = 1; length <= Math.min(3, phone.length() - 2); length++) {
            if (CALLING_CODES.contains(Integer.parseInt(phone.substring(1, length + 1)))) {
                return phone.length() - length - 1 <= 12;
            }
        }
        return false;
    }
}
