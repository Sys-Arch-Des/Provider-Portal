package com.roomscanner.pp.rating.cp;

/** Rating figures PP can ask CP for in CP-02 (PP contract v0.6.1 §6, CP contract v0.6 CP-02). */
public enum RatingMetric {
    OVERALL,
    SERVICE,
    FRIENDLINESS,
    ROOM;

    /** The three subcategories; Overall comes back on its own in the reply's {@code overall}. */
    public boolean isSubcategory() {
        return this != OVERALL;
    }
}
