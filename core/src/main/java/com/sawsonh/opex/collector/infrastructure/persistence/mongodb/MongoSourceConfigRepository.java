package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.mongodb.client.model.Projections;
import com.sawsonh.opex.collector.application.port.out.ConfiguredSourceUnit;
import com.sawsonh.opex.collector.application.port.out.SourceConfigRepository;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reads {@code tenant_configurations}; never writes it. */
public final class MongoSourceConfigRepository implements SourceConfigRepository {

  private static final Logger LOG = LoggerFactory.getLogger(MongoSourceConfigRepository.class);
  private static final Pattern GITHUB_KEY = Pattern.compile("([A-Za-z0-9-]+)/([A-Za-z0-9._-]+)");

  private final MongoClientHolder holder;

  public MongoSourceConfigRepository(MongoClientHolder holder) {
    this.holder = holder;
  }

  // @spec PER-CFG-001, PER-CFG-002, PER-CFG-003
  @Override
  public List<ConfiguredSourceUnit> configuredSourceUnits() {
    return MongoErrors.translating(
        () -> {
          List<ConfiguredSourceUnit> units = new ArrayList<>();
          holder
              .database()
              .getCollection(CollectionNames.TENANT_CONFIGURATIONS)
              .find()
              .projection(Projections.include("tenantId", "github.items"))
              .forEach(config -> addGitHubRepos(config, units));
          return units;
        });
  }

  // @spec PER-CFG-004
  private static void addGitHubRepos(Document config, List<ConfiguredSourceUnit> units) {
    if (!(config.get("github") instanceof Document github)) {
      return;
    }
    if (!(config.get("tenantId") instanceof ObjectId id)
        || !(github.get("items") instanceof List<?> items)) {
      LOG.warn("Skipped the GitHub configuration of tenant {}", config.get("_id"));
      return;
    }
    TenantId tenant = new TenantId(id.toHexString());
    for (Object item : items) {
      Object key = item instanceof Document entry ? entry.get("key") : null;
      Matcher matcher = GITHUB_KEY.matcher(key instanceof String text ? text : "");
      if (matcher.matches()) {
        units.add(
            new ConfiguredSourceUnit(
                tenant, Collector.GITHUB, new Repo(matcher.group(1), matcher.group(2))));
      } else {
        LOG.warn("Skipped a GitHub repo that can't be read, of tenant {}", tenant.value());
      }
    }
  }
}
