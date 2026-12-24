package com.roomscanner.pp.room.branch;

/** One city a branch can be in. Rooms of a branch are priced in the city's currency. */
public record CityView(String cityCode, String name, String countryCode, String currency) {

    static CityView from(ServiceCity city) {
        return new CityView(city.getCityCode(), city.getName(), city.getCountryCode(), city.getCurrency());
    }
}
