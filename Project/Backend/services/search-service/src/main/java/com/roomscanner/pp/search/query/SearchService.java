package com.roomscanner.pp.search.query;

import java.util.List;
import java.util.UUID;

import com.roomscanner.pp.search.query.SearchRepository.FoundProvider;
import com.roomscanner.pp.search.shard.UnknownRoomException;
import org.springframework.stereotype.Service;

/** Answers the three searches of the contract: providers (PP-01), a provider's rooms (PP-02) and one room (PP-03). */
@Service
public class SearchService {

    static final int MAX_PAGE_SIZE = 50;

    private final SearchRepository repository;

    public SearchService(SearchRepository repository) {
        this.repository = repository;
    }

    /**
     * @param cursor null for the first page
     * @throws IllegalArgumentException if the page size or cursor is wrong (maps to VALIDATION_ERROR)
     */
    public ProviderPage findProviders(SearchCriteria criteria, String cursor, int pageSize) {
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("limit must be from 1 to " + MAX_PAGE_SIZE);
        }
        PagePosition after = cursor == null ? null : PagePosition.fromCursor(cursor, criteria);
        // One more than the page: it tells whether there is a next page.
        List<FoundProvider> found = repository.findProviders(criteria, after, pageSize + 1);
        List<FoundProvider> page = found.subList(0, Math.min(pageSize, found.size()));
        String next = found.size() > pageSize ? page.getLast().position().toCursor(criteria) : null;
        return new ProviderPage(page.stream().map(FoundProvider::summary).toList(), next);
    }

    /** A known provider without a matching room gets an empty list. */
    public ProviderRooms findRooms(UUID providerId, SearchCriteria criteria) {
        ProviderSummary provider = repository.findProvider(providerId, criteria)
                .orElseThrow(() -> new UnknownProviderException(providerId, criteria.listing().city()));
        return new ProviderRooms(provider, repository.findRooms(providerId, criteria));
    }

    public RoomDetail findRoom(UUID roomId, Stay stay) {
        // An archived room still has its route, but no listing.
        return repository.findRoom(roomId, stay).orElseThrow(() -> new UnknownRoomException(roomId));
    }

    /** The same room with its property's name and rating, for the Guest view. */
    public GuestRoom findGuestRoom(UUID roomId, Stay stay) {
        return repository.findGuestRoom(roomId, stay).orElseThrow(() -> new UnknownRoomException(roomId));
    }
}
