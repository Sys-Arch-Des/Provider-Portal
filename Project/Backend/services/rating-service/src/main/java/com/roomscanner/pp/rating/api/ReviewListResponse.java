package com.roomscanner.pp.rating.api;

import com.roomscanner.pp.rating.cp.ReviewPage;
import java.util.List;

/**
 * Body of {@code GET /api/v1/ratings/reviews}: one CP page as CP sent it (M2-51b). The items are CP's active reviews
 * with only the fields the contract allows; {@code nextCursor} is CP's, {@code null} on the last page. PP never
 * filters a page or works out statistics from it, so the page is exactly what CP returned.
 */
public record ReviewListResponse(List<ReviewPage.Review> items, String nextCursor) {

    static ReviewListResponse from(ReviewPage page) {
        return new ReviewListResponse(page.items(), page.nextCursor());
    }
}
