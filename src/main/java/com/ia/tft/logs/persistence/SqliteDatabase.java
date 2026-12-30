package com.ia.tft.logs.persistence;

import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Value;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;

@Context
public class SqliteDatabase {
    private static final List<String> MIGRATIONS = List.of("db/migration/V1__initial_schema.sql", "db/migration/V2__match_finalization_history.sql");
    private final String jdbcUrl;

    public SqliteDatabase(@Value("${storage.sqlite.path:./data/tft-logs.db}") String databasePath) {
        Path path = Path.of(databasePath).toAbsolutePath().normalize();
        this.jdbcUrl = "jdbc:sqlite:" + path;
    }

    @PostConstruct
    public void initialize() {
        try {
            Path path = Path.of(jdbcUrl.substring("jdbc:sqlite:".length()));
            Files.createDirectories(path.getParent());
            try (Connection connection = DriverManager.getConnection(jdbcUrl);
                 Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA synchronous=FULL");
                statement.execute("PRAGMA foreign_keys=ON");
                statement.execute("PRAGMA busy_timeout=5000");
            }
            migrate();
        } catch (IOException | SQLException exception) {
            throw new IllegalStateException("Could not initialize SQLite database", exception);
        }
    }

    public Connection openConnection() throws SQLException {
        Connection connection = DriverManager.getConnection(jdbcUrl);
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA busy_timeout=5000");
            statement.execute("PRAGMA synchronous=FULL");
        } catch (SQLException exception) {
            connection.close();
            throw exception;
        }
        return connection;
    }

    public boolean isReady() {
        try (Connection connection = openConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT version FROM schema_migrations ORDER BY version DESC LIMIT 1")) {
            return result.next() && result.getInt(1) >= MIGRATIONS.size();
        } catch (SQLException exception) {
            return false;
        }
    }

    private void migrate() throws SQLException, IOException {
        try (Connection connection = openConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("""
                    CREATE TABLE IF NOT EXISTS schema_migrations (
                        version INTEGER PRIMARY KEY,
                        description TEXT NOT NULL,
                        checksum TEXT NOT NULL,
                        installed_at TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now'))
                    )
                    """);
            }

            for (String resource : MIGRATIONS) {
                byte[] bytes;
                try (InputStream input = getClass().getClassLoader().getResourceAsStream(resource)) {
                    if (input == null) {
                        throw new IOException("Missing migration resource: " + resource);
                    }
                    bytes = input.readAllBytes();
                }
                String checksum = sha256(bytes);
                int version = migrationVersion(resource);
                String description = migrationDescription(resource);

                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT checksum FROM schema_migrations WHERE version = ?")) {
                    query.setInt(1, version);
                    try (ResultSet result = query.executeQuery()) {
                        if (result.next()) {
                            if (!checksum.equals(result.getString(1))) {
                                throw new IllegalStateException("Applied migration checksum changed: " + resource);
                            }
                            continue;
                        }
                    }
                }

                executeStatements(connection, new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO schema_migrations(version, description, checksum) VALUES (?, ?, ?)")) {
                    insert.setInt(1, version);
                    insert.setString(2, description);
                    insert.setString(3, checksum);
                    insert.executeUpdate();
                }
            }
            connection.commit();
        } catch (SQLException | IOException | RuntimeException exception) {
            throw exception;
        }
    }

    private static void executeStatements(Connection connection, String script) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            for (String sql : script.split(";")) {
                if (!sql.isBlank()) {
                    statement.execute(sql.trim());
                }
            }
        }
    }

    private static int migrationVersion(String resource) {
        String filename = resource.substring(resource.lastIndexOf('/') + 1);
        return Integer.parseInt(filename.substring(1, filename.indexOf("__")));
    }

    private static String migrationDescription(String resource) {
        String filename = resource.substring(resource.lastIndexOf('/') + 1);
        return filename.substring(filename.indexOf("__") + 2, filename.lastIndexOf('.')).replace('_', ' ');
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available", impossible);
        }
    }

    @PreDestroy
    public void checkpoint() {
        try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not checkpoint SQLite database", exception);
        }
    }
}
