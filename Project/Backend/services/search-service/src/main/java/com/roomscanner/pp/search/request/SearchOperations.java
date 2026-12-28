package com.roomscanner.pp.search.request;

import com.roomscanner.pp.messaging.KafkaOperation;

/**
 * The internal request the Event Service sends for a favourited event (PP-07a). Not part of the CP contract, so it is not
 * in {@code KafkaOperations}. The Event Service can't depend on this service, so it takes the names from the PP API
 * contract §2 ("PP-internal request/reply").
 */
final class SearchOperations {

    /** Request {@code { country, city, date }}; reply {@code { providers }}, see {@link TopProviders}. */
    static final KafkaOperation TOP_PROVIDERS = new KafkaOperation("PP-SEARCH-TOP-PROVIDERS",
            "pp.search.top.request", "provider.top.request", "pp.search.top.response", "provider.top.response");

    private SearchOperations() {
    }
}
