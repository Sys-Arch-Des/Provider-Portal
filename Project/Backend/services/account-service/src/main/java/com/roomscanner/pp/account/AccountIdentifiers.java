package com.roomscanner.pp.account;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.google.i18n.phonenumbers.PhoneNumberUtil;

final class AccountIdentifiers {
    static final int MAX_EMAIL_LENGTH = 254;
    static final int MAX_PHONE_LENGTH = 16;

    private static final Pattern EMAIL = Pattern.compile("[a-z0-9_-]+@[a-z0-9_-]+(?:\\.[a-z0-9_-]+)+");
    private static final Pattern PHONE = Pattern.compile("\\+[1-9][0-9]{1,14}");
    private static final Set<Integer> CALLING_CODES = PhoneNumberUtil.getInstance().getSupportedCallingCodes();

    private AccountIdentifiers() {}

    static String normalizeEmail(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }

    static String normalizePhone(String value) {
        return value.strip();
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
