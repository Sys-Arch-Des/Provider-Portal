package com.roomscanner.pp.account;

import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class DirectoryLoginRouteResolver implements LoginRouteResolver {

    private final JdbcTemplate directory;

    DirectoryLoginRouteResolver(@Qualifier("directoryDataSource") DataSource directory) {
        this.directory = new JdbcTemplate(directory);
    }

    @Override
    public Optional<Route> resolve(Identifier identifier) {
        return directory.query("""
                SELECT entry.account_id, shard.destination_ref
                  FROM login_directory_entry entry
                  JOIN account_placement placement USING (account_id)
                  JOIN shard USING (shard_id)
                 WHERE entry.identifier_type = ? AND entry.identifier_value = ?
                   AND entry.state = 'CURRENT' AND placement.status = 'PLACED'
                """, (rs, row) -> new Route(rs.getObject("account_id", UUID.class),
                rs.getString("destination_ref")), identifier.type().name(), identifier.value()).stream().findFirst();
    }
}
