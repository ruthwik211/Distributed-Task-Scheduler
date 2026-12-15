package com.ruthwik.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.TreeSet;

public final class CanonicalJson {
  private static final int MAX_PAYLOAD_BYTES = 16 * 1024;

  private CanonicalJson() {}

  public static JsonNode normalize(JsonNode value) {
    if (value.isObject()) {
      ObjectNode result = JsonNodeFactory.instance.objectNode();
      var names = new TreeSet<String>();
      value.fieldNames().forEachRemaining(names::add);
      names.forEach(name -> result.set(name, normalize(value.get(name))));
      return result;
    }
    if (value.isArray()) {
      ArrayNode result = JsonNodeFactory.instance.arrayNode();
      value.forEach(item -> result.add(normalize(item)));
      return result;
    }
    if (value.isDouble() || value.isFloat()) {
      throw new IllegalArgumentException("Payload numbers must be parsed as exact decimals");
    }
    if (value.isNumber()) return DecimalNode.valueOf(value.decimalValue().stripTrailingZeros());
    return value;
  }

  public static String payload(JsonNode value) {
    if (value == null || !value.isObject())
      throw new IllegalArgumentException("payload must be a JSON object");
    String normalized = normalize(value).toString();
    if (normalized.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES)
      throw new IllegalArgumentException("payload exceeds 16 KiB");
    return normalized;
  }

  public static void validateKey(String key) {
    if (key == null || !key.matches("[!-~]{1,200}"))
      throw new IllegalArgumentException(
          "idempotency key must contain 1..200 printable ASCII characters without spaces");
  }

  public static String hash(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
