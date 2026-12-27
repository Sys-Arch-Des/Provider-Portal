package com.roomscanner.pp.room.branch;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The cities of the sub-region, for the city choice of "2.4 Add a property". The same list for every provider. */
@RestController
@RequestMapping("/api/v1/cities")
class CityController {

    private final CityCatalog cities;

    CityController(CityCatalog cities) {
        this.cities = cities;
    }

    @GetMapping
    List<CityView> list() {
        return cities.all().stream().map(CityView::from).toList();
    }
}
