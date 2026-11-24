package info.schnatterer.pmcaMediaProbe;

import java.math.BigDecimal;

final class ProbeChecks {
    private ProbeChecks() {
    }

    // Preserve Sony's raw date representation; do not guess its epoch or units.
    static int compareDates(String left, String right) {
        try {
            return new BigDecimal(left).compareTo(new BigDecimal(right));
        } catch (NumberFormatException e) {
            return left.compareTo(right);
        }
    }

    static boolean inRange(String value, String lower, String upper) {
        return compareDates(value, lower) >= 0 && compareDates(value, upper) <= 0;
    }

    static String category(String jpeg, String raw) {
        boolean hasJpeg = "1".equals(jpeg);
        boolean hasRaw = "1".equals(raw);
        if (hasJpeg && hasRaw) {
            return "pair";
        }
        if (hasRaw) {
            return "raw";
        }
        return hasJpeg ? "jpeg" : "unknown";
    }
}
