package com.eventix.common.util;

/**
 * Tiện ích che bớt (masking) thông tin nhạy cảm như email, số điện thoại
 * nhằm chống lộ thông tin cá nhân khi tra cứu người nhận vé.
 */
public final class MaskingUtils {

    private MaskingUtils() {
    }

    public static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        String trimmed = email.trim();
        int atIndex = trimmed.indexOf('@');
        if (atIndex <= 0) {
            return "***";
        }
        String local = trimmed.substring(0, atIndex);
        String domain = trimmed.substring(atIndex);

        if (local.length() > 3) {
            return local.substring(0, 3) + "***" + domain;
        }
        if (local.length() > 1) {
            return local.charAt(0) + "***" + domain;
        }
        return "***" + domain;
    }

    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String trimmed = phone.trim();
        int len = trimmed.length();
        if (len >= 6) {
            return trimmed.substring(0, 3) + "***" + trimmed.substring(len - 3);
        }
        if (len >= 3) {
            return trimmed.charAt(0) + "***" + trimmed.charAt(len - 1);
        }
        return "***";
    }
}

