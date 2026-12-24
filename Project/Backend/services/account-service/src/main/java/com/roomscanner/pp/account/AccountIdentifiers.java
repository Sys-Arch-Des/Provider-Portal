package com.roomscanner.pp.account;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat;

final class AccountIdentifiers {
    static final int MAX_EMAIL_LENGTH = 254;
    static final int MAX_PHONE_LENGTH = 16;

    private static final Pattern EMAIL = Pattern.compile("[a-z0-9_-]+@[a-z0-9_-]+(?:\\.[a-z0-9_-]+)+");
    private static final Pattern PHONE = Pattern.compile("\\+[1-9][0-9]{1,14}");
    private static final PhoneNumberUtil PHONES = PhoneNumberUtil.getInstance();
    private static final Set<Integer> CALLING_CODES = PHONES.getSupportedCallingCodes();

    private AccountIdentifiers() {}

    static String normalizeEmail(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * The canonical E.164 form, so registration, profile edits and sign-in hold and look up the same number:
     * "+840914000001" becomes "+84914000001", because 0 is Vietnam's national trunk prefix and is not dialled
     * after +84. A value that is not a valid international number is only stripped; {@link #validPhone} rejects it.
     */
    static String normalizePhone(String value) {
        String phone = value.strip();
        if (!validPhone(phone)) return phone;
        try {
            return PHONES.format(PHONES.parse(phone, null), PhoneNumberFormat.E164);
        } catch (NumberParseException e) {
            return phone;
        }
    }

    static boolean validEmail(String email) {
        return email.length() <= MAX_EMAIL_LENGTH && EMAIL.matcher(email).matches();
    }

    static boolean validPhone(String phone) {
        if (!PHONE.matcher(phone).matches()) return false;
        for (int length = 1; length <= Math.min(3, phone.length() - 2); length++) {
            if (CALLING_CODES.contains(Integer.parseInt(phone.substring(1, length + 1)))) {
                return phone.length() - length - 1 <= 12;
            }
        }
        return false;
    }
}
