package com.roomscanner.pp.account;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.i18n.phonenumbers.PhoneNumberUtil;

import com.roomscanner.pp.account.ProfileService.ProfileFailure;
import com.roomscanner.pp.account.RegistrationFailure.FieldError;

/**
 * Body of PATCH /api/v1/providers/me/profile (M2-28b). Each field is null when the request leaves it out.
 * Only the fields of the allowed-edit matrix (design §5.3) are accepted; limits match registration (2.1).
 */
record ProfileEdit(String companyName, String phone, String countryOfResidence, String addressLine, String city,
                   String category) {
    static final Set<String> CATEGORIES = Set.of("RESORT", "HOTEL", "MOTEL_HOSTEL", "HOMESTAY");
    private static final Set<String> EDITABLE = Set.of("companyName", "phoneCountryCode", "phoneNumber",
            "countryOfResidence", "addressLine", "city", "category");
    /** Fields of ProfileView, or account data, that exist but cannot be changed here. */
    private static final Set<String> READ_ONLY = Set.of("accountId", "version", "authType", "ssoProvider", "email",
            "displayName", "logo", "editableFields", "password", "role", "status");
    private static final Pattern CALLING_CODE = Pattern.compile("\\+[1-9][0-9]{0,2}");
    private static final Pattern DIGITS = Pattern.compile("[0-9]{1,12}");
    private static final Set<Integer> CALLING_CODES = PhoneNumberUtil.getInstance().getSupportedCallingCodes();

    static ProfileEdit parse(JsonNode body) {
        if (body == null || !body.isObject() || body.isEmpty()) {
            throw ProfileFailure.validation(List.of(new FieldError("body", "Send at least one field to change.")));
        }
        var readOnly = new ArrayList<FieldError>();
        var errors = new ArrayList<FieldError>();
        body.fieldNames().forEachRemaining(field -> {
            if (READ_ONLY.contains(field)) readOnly.add(new FieldError(field, "This field cannot be changed here."));
            else if (!EDITABLE.contains(field)) errors.add(new FieldError("body", "Unexpected profile field."));
        });
        if (!readOnly.isEmpty()) throw ProfileFailure.notEditable(readOnly);

        String companyName = text(body, "companyName", 255, errors);
        String addressLine = text(body, "addressLine", 1000, errors);
        String city = text(body, "city", 200, errors);
        String category = text(body, "category", 20, errors);
        if (category != null && !CATEGORIES.contains(category)) {
            errors.add(new FieldError("category", "Choose a category from the list."));
        }
        String country = text(body, "countryOfResidence", 2, errors);
        if (country != null) {
            country = country.toUpperCase(Locale.ROOT);
            if (!country.matches("[A-Z]{2}")) {
                errors.add(new FieldError("countryOfResidence", "Choose a country of residence from the list."));
            }
        }
        String phone = phone(body, errors);
        if (!errors.isEmpty()) throw ProfileFailure.validation(errors);
        return new ProfileEdit(companyName, phone, country, addressLine, city, category);
    }

    /** A stable form of the edit, so a repeated Idempotency-Key can be checked against the original body. */
    String fingerprint() {
        var fields = new TreeMap<String, String>();
        if (companyName != null) fields.put("companyName", companyName);
        if (phone != null) fields.put("phone", phone);
        if (countryOfResidence != null) fields.put("countryOfResidence", countryOfResidence);
        if (addressLine != null) fields.put("addressLine", addressLine);
        if (city != null) fields.put("city", city);
        if (category != null) fields.put("category", category);
        var text = new StringBuilder();
        fields.forEach((name, value) -> text.append(name).append('=').append(value.length()).append(':')
                .append(value).append(';'));
        return RegistrationSecrets.hash(text.toString());
    }

    /**
     * The two phone inputs travel together and are stored as one canonical E.164 number, as registration stores it:
     * "+84" and "0914000001" become "+84914000001", the number the directory uses for sign-in.
     */
    private static String phone(JsonNode body, List<FieldError> errors) {
        boolean hasCode = body.has("phoneCountryCode");
        boolean hasNumber = body.has("phoneNumber");
        if (!hasCode && !hasNumber) return null;
        if (hasCode != hasNumber) {
            errors.add(new FieldError("phone", "Send the dialling code and the number together."));
            return null;
        }
        String code = text(body, "phoneCountryCode", 4, errors);
        String number = text(body, "phoneNumber", 12, errors);
        if (code == null || number == null) return null;
        if (!CALLING_CODE.matcher(code).matches() || !CALLING_CODES.contains(Integer.parseInt(code.substring(1)))) {
            errors.add(new FieldError("phone", "Start with a valid dialling code, for example +84."));
            return null;
        }
        if (!DIGITS.matcher(number).matches()) {
            errors.add(new FieldError("phone", "Use 1 to 12 digits after the dialling code."));
            return null;
        }
        // The same canonical form as registration and sign-in, so a number typed with a 0 is the same number.
        String normalised = AccountIdentifiers.normalizePhone(code + number);
        if (!AccountIdentifiers.validPhone(normalised)) {
            errors.add(new FieldError("phone", "Enter a valid phone number for this dialling code."));
            return null;
        }
        return normalised;
    }

    private static String text(JsonNode body, String field, int maximum, List<FieldError> errors) {
        if (!body.has(field)) return null;
        JsonNode node = body.get(field);
        String value = node.isTextual() ? node.textValue().strip() : "";
        if (value.isEmpty() || value.length() > maximum || value.indexOf(0) >= 0) {
            String target = field.startsWith("phone") ? "phone" : field;
            errors.add(new FieldError(target, "Enter a value of at most " + maximum + " characters."));
            return null;
        }
        return value;
    }
}
