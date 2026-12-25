package com.shopops.seed;

import com.shopops.seed.catalog.SeedCatalog;
import com.shopops.seed.generator.SeedDataGenerator;
import com.shopops.seed.validator.SeedValidator;
import com.shopops.seed.writer.SeedJdbcWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Orchestrates T05 base seed: validate request -> deterministic plan -> advisory lock ->
 * single transaction write/validate -> safe summary.
 */
@Service
public class SeedService {
    private static final String LOCK_NAME = "shopops.seed.base";
    private static final int LOCK_TIMEOUT_SECONDS = 30;
    private static final Set<String> ALLOWED_ENVS = Set.of("dev", "test", "demo");

    private final DataSource dataSource;
    private final TransactionTemplate transactionTemplate;
    private final SeedDataGenerator generator;
    private final SeedJdbcWriter writer;
    private final SeedValidator validator;
    private final SeedCatalog catalog;

    public SeedService(DataSource dataSource,
                       PlatformTransactionManager transactionManager,
                       SeedDataGenerator generator,
                       SeedJdbcWriter writer,
                       SeedValidator validator,
                       SeedCatalog catalog) {
        this.dataSource = dataSource;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.generator = generator;
        this.writer = writer;
        this.validator = validator;
        this.catalog = catalog;
    }

    public SeedSummary execute(SeedRequest request) {
        validateRequest(request);
        SeedPlan plan = generator.generate(request, catalog);
        long started = System.currentTimeMillis();

        try (Connection lockConnection = dataSource.getConnection()) {
            if (!acquireLock(lockConnection)) {
                throw new IllegalStateException("Unable to acquire seed advisory lock within "
                        + LOCK_TIMEOUT_SECONDS + "s");
            }
            try {
                Map<String, SeedSummary.EntityCount> counts = transactionTemplate.execute(status -> {
                    Map<String, SeedSummary.EntityCount> written = writer.write(plan, request);
                    List<String> errors = validator.validate(plan, request);
                    if (!errors.isEmpty()) {
                        throw new SeedValidationException(errors);
                    }
                    return written;
                });
                long elapsed = System.currentTimeMillis() - started;
                return new SeedSummary(
                        request.seedVersion(),
                        request.randomSeed(),
                        request.storeCount(),
                        request.productsPerStore(),
                        request.minSkusPerProduct(),
                        request.maxSkusPerProduct(),
                        request.shopopsEnv(),
                        counts == null ? Map.of() : counts,
                        true,
                        elapsed);
            } finally {
                releaseLock(lockConnection);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Seed database lock operation failed", ex);
        }
    }

    public void validateRequest(SeedRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Seed request is required");
        }
        if (request.seedVersion() == null || !request.seedVersion().matches("[A-Za-z0-9._-]{1,58}")) {
            throw new IllegalArgumentException("seed_version must match [A-Za-z0-9._-]{1,58}");
        }
        String env = request.shopopsEnv() == null ? "" : request.shopopsEnv().trim().toLowerCase();
        if (!ALLOWED_ENVS.contains(env)) {
            throw new IllegalArgumentException("SHOPOPS_ENV must be one of dev/test/demo; refusing seed in env="
                    + request.shopopsEnv());
        }
        String password = request.seedPassword();
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("SHOPOPS_SEED_PASSWORD is required for seeding");
        }
        String normalized = password.trim().toLowerCase();
        if (normalized.startsWith("change-me") || normalized.startsWith("replace-me")) {
            throw new IllegalArgumentException("SHOPOPS_SEED_PASSWORD must not be a placeholder value");
        }
        if (request.storeCount() < 1 || request.productsPerStore() < 1) {
            throw new IllegalArgumentException("store_count and products_per_store must be positive");
        }
        if (request.minSkusPerProduct() < 1 || request.maxSkusPerProduct() < request.minSkusPerProduct()
                || request.maxSkusPerProduct() > 5) {
            throw new IllegalArgumentException("SKU range must satisfy 1 <= min <= max <= 5");
        }
        if (request.bcryptCost() < 12 || request.bcryptCost() > 16) {
            throw new IllegalArgumentException("bcrypt cost must be 12 or stronger (12-16 supported)");
        }
        long totalSkus = computeTotalSkus(request.productsPerStore(), request.minSkusPerProduct(),
                request.maxSkusPerProduct()) * (long) request.storeCount();
        if (totalSkus < 300 || totalSkus > 1500) {
            throw new IllegalArgumentException("Total SKU count must be within 300-1500, configured=" + totalSkus);
        }
    }

    private static long computeTotalSkus(int products, int minSkus, int maxSkus) {
        int range = maxSkus - minSkus + 1;
        int base = products / range;
        int remainder = products % range;
        long total = 0;
        for (int c = minSkus; c <= maxSkus; c++) {
            int n = base + ((c - minSkus) < remainder ? 1 : 0);
            total += (long) n * c;
        }
        return total;
    }

    private boolean acquireLock(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT GET_LOCK(?, ?)")) {
            statement.setString(1, LOCK_NAME);
            statement.setInt(2, LOCK_TIMEOUT_SECONDS);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() && rs.getInt(1) == 1;
            }
        }
    }

    private void releaseLock(Connection connection) {
        try (PreparedStatement statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            statement.setString(1, LOCK_NAME);
            statement.executeQuery().close();
        } catch (SQLException ignored) {
            // Lock is also released when the pooled connection is closed; never mask seed outcome.
        }
    }
}
