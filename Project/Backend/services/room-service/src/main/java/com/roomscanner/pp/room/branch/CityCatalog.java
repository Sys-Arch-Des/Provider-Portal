package com.roomscanner.pp.room.branch;

import com.roomscanner.pp.room.shard.Shards;
import com.roomscanner.pp.room.web.RoomServiceException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * The agreed cities, which decide a branch's country and so its shard. Every shard has the same list and only a
 * migration changes it, so it is read once at startup.
 */
@Component
public class CityCatalog {

    private final Map<String, ServiceCity> cities;

    CityCatalog(Shards shards, ServiceCityRepository repository) {
        String anyCountry = shards.countries().iterator().next();
        this.cities = shards.read(anyCountry, repository::findAll).stream()
                .collect(Collectors.toUnmodifiableMap(ServiceCity::getCityCode, Function.identity()));
        Set<String> cityCountries = cities.values().stream()
                .map(ServiceCity::getCountryCode).collect(Collectors.toSet());
        if (!cityCountries.equals(shards.countries())) {
            throw new IllegalStateException("service_city has countries " + cityCountries
                    + " but room.databases.shards has " + shards.countries());
        }
    }

    /** Every agreed city, by country and then by name. */
    public List<ServiceCity> all() {
        return cities.values().stream()
                .sorted(Comparator.comparing(ServiceCity::getCountryCode).thenComparing(ServiceCity::getName))
                .toList();
    }

    /** A city a provider asked for. Rejects one outside the sub-region (PP-ROOM-S01). */
    public ServiceCity require(String cityCode) {
        ServiceCity city = cities.get(cityCode);
        if (city == null) {
            throw RoomServiceException.cityOutsideSubregion(cityCode);
        }
        return city;
    }
}
