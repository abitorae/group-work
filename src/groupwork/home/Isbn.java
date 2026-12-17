package groupwork.home;

/**
 * ISBN-13 validation for the {@code /isbn} lookup (roadmap Should item 9).
 *
 * <p>Implements the standard EAN/ISBN-13 modulo-10 check digit directly — no
 * new dependency. The first 12 digits are weighted 1,3,1,3,... and the check
 * digit is {@code (10 - sum mod 10) mod 10}. Hyphens, spaces and an optional
 * {@code ISBN} prefix are ignored before validation.</p>
 */
public final class Isbn {

    private Isbn() {
    }

    /** Returns {@code true} when {@code raw} is a valid ISBN-13. */
    public static boolean isValid(String raw) {
        String digits = digits(raw);
        if (digits.length() != 13) {
            return false;
        }
        // ISBN-13 is an EAN with a 978/979 bookland prefix.
        if (!(digits.startsWith("978") || digits.startsWith("979"))) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            int digit = digits.charAt(i) - '0';
            // Even indexes (1st, 3rd, ...) weight 1; odd indexes weight 3.
            sum += (i % 2 == 0) ? digit : digit * 3;
        }
        int check = (10 - (sum % 10)) % 10;
        return check == (digits.charAt(12) - '0');
    }

    /**
     * Strips everything except digits. Exposed package-private so the lookup
     * path can reuse the identical normalization.
     */
    static String digits(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
