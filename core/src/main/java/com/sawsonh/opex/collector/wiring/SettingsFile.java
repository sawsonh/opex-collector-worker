package com.sawsonh.opex.collector.wiring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * One YAML settings file, read as dotted keys such as {@code retry.baseDelay}. Its errors name the
 * file and key, never the value.
 */
public final class SettingsFile {

  private final String name;
  private final Map<String, JsonNode> values = new TreeMap<>();

  private SettingsFile(String name) {
    this.name = name;
  }

  /**
   * Reads a file that may hold only {@code knownKeys}. {@code resources} answers null for a missing
   * file.
   */
  public static SettingsFile load(
      String name, Function<String, InputStream> resources, Set<String> knownKeys) {
    SettingsFile file = new SettingsFile(name);
    try (InputStream in = resources.apply(name)) {
      if (in == null) {
        throw new ConfigurationException(name + " is missing", null);
      }
      file.flatten("", new YAMLMapper().readTree(in));
    } catch (IOException e) {
      // The cause could quote the file, so it's left out.
      throw new ConfigurationException(name + " can't be read", null);
    }
    for (String key : file.values.keySet()) {
      if (!knownKeys.contains(key)) {
        throw new ConfigurationException(name + ": unknown key " + key, null);
      }
    }
    return file;
  }

  /** The key's value converted by {@code rule}, which throws or answers null if it's invalid. */
  public <T> T required(String key, Function<JsonNode, T> rule) {
    return optional(key, rule).orElseThrow(() -> invalid(key));
  }

  /** As {@link #required}, but empty when the key is absent. */
  public <T> Optional<T> optional(String key, Function<JsonNode, T> rule) {
    JsonNode value = values.get(key);
    if (value == null) {
      return Optional.empty();
    }
    T converted;
    try {
      converted = rule.apply(value);
    } catch (RuntimeException e) {
      throw invalid(key);
    }
    if (converted == null) {
      throw invalid(key);
    }
    return Optional.of(converted);
  }

  private ConfigurationException invalid(String key) {
    return new ConfigurationException(name + ": " + key + " is missing or invalid", null);
  }

  private void flatten(String prefix, JsonNode node) {
    if (node.isObject()) {
      node.properties()
          .forEach(
              field ->
                  flatten(
                      prefix.isEmpty() ? field.getKey() : prefix + "." + field.getKey(),
                      field.getValue()));
    } else if (!prefix.isEmpty()) {
      values.put(prefix, node);
    } else if (!node.isMissingNode() && !node.isNull()) {
      throw new ConfigurationException(name + " isn't a list of settings", null);
    }
  }
}
