package com.roomscanner.pp.search.query;

import java.util.List;

/** The PP-01 result. {@code nextCursor} is null on the last page. */
public record ProviderPage(List<ProviderSummary> items, String nextCursor) {
}
