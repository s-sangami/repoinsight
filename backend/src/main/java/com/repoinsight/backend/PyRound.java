package com.repoinsight.backend;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Number helpers that match what risk.py produces. Python's round(x, n) and format(x, ".0f") round
 * the exact binary value of the double, with exact ties going to even; "round half up" or
 * String.format("%.0f") can differ (for example on 30.5).
 */
final class PyRound {

    private PyRound() {}

    /** round(x, digits) */
    static double round(double x, int digits) {
        return new BigDecimal(x).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
    }

    /** format(x, ".0f") */
    static String fixed0(double x) {
        return new BigDecimal(x).setScale(0, RoundingMode.HALF_EVEN).toPlainString();
    }

    /** int(percentile / 100 * (n - 1)): the index of the cap value in a sorted list of n values. */
    static int percentileIndex(double percentile, int n) {
        return (int) (percentile / 100 * (n - 1));
    }
}
