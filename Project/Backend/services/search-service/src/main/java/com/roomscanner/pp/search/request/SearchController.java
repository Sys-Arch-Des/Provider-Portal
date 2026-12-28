package com.roomscanner.pp.search.request;

import java.time.LocalDate;

import com.roomscanner.pp.search.query.GuestRoom;
import com.roomscanner.pp.search.query.ProviderPage;
import com.roomscanner.pp.search.query.ProviderRooms;
import com.roomscanner.pp.search.query.SearchService;
import com.roomscanner.pp.search.query.Stay;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The same searches as {@link SearchResponder}, for the Guest view of our own web app, so a provider sees what the
 * customers of CP see. The criteria are query parameters; a filter with several values is written {@code a,b}.
 */
@RestController
@RequestMapping("/api/v1/search")
class SearchController {

    private final SearchService search;

    SearchController(SearchService search) {
        this.search = search;
    }

    @GetMapping("/providers")
    ProviderPage providers(@ModelAttribute SearchPayload request) {
        return search.findProviders(request.toCriteria(), request.cursor(), request.pageSize());
    }

    @GetMapping("/providers/{providerId}/rooms")
    ProviderRooms rooms(@PathVariable String providerId, @ModelAttribute SearchPayload request) {
        return search.findRooms(SearchPayload.id("providerId", providerId), request.toCriteria());
    }

    @GetMapping("/rooms/{roomId}")
    GuestRoom room(@PathVariable String roomId, @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate checkIn,
            @RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate checkOut) {
        return search.findGuestRoom(SearchPayload.id("roomId", roomId), new Stay(checkIn, checkOut));
    }
}
