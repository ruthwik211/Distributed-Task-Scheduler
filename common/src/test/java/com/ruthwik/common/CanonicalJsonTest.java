package com.ruthwik.common;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class CanonicalJsonTest {
  private final ObjectMapper mapper = configuredMapper();

  private static ObjectMapper configuredMapper() {
    var builder = new org.springframework.http.converter.json.Jackson2ObjectMapperBuilder();
    new JsonConfiguration().exactJsonNumbers().customize(builder);
    return builder.build();
  }

  @Test
  void highPrecisionDecimalsRemainDistinctBeforeHashing() throws Exception {
    var first = mapper.readTree("{\"amount\":0.1234567890123456789012345678901}");
    var second = mapper.readTree("{\"amount\":0.1234567890123456789012345678902}");
    assertThat(first.get("amount").isBigDecimal()).isTrue();
    assertThat(CanonicalJson.payload(first)).contains("0.1234567890123456789012345678901");
    assertThat(CanonicalJson.hash(CanonicalJson.payload(first)))
        .isNotEqualTo(CanonicalJson.hash(CanonicalJson.payload(second)));
    assertThat(
            CanonicalJson.payload(
                mapper.readTree("{\"amount\":1234567890123456789012345678901e-31}")))
        .isEqualTo(CanonicalJson.payload(first));
  }

  @Test
  void rejectsAlreadyRoundedFloatingPointTrees() throws Exception {
    assertThatThrownBy(() -> CanonicalJson.payload(new ObjectMapper().readTree("{\"amount\":0.1}")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void nestedKeysAndNumbersNormalize() throws Exception {
    assertThat(CanonicalJson.payload(mapper.readTree("{\"z\":[1.0,{\"b\":2,\"a\":3}],\"a\":0}")))
        .isEqualTo(
            CanonicalJson.payload(mapper.readTree("{\"a\":0.0,\"z\":[1,{\"a\":3.0,\"b\":2}]}")));
  }

  @Test
  void arrayOrderRemainsSemantic() throws Exception {
    assertThat(CanonicalJson.payload(mapper.readTree("{\"a\":[1,2]}")))
        .isNotEqualTo(CanonicalJson.payload(mapper.readTree("{\"a\":[2,1]}")));
  }

  @Test
  void validatesShapeAndSize() throws Exception {
    assertThatThrownBy(() -> CanonicalJson.payload(mapper.readTree("[]")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> CanonicalJson.payload(mapper.createObjectNode().put("s", "x".repeat(16385))))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void rejectsUnsafeHeaderKeys() {
    for (String key : new String[] {"", "a b", "a\r\nb", "é", "x".repeat(201)})
      assertThatThrownBy(() -> CanonicalJson.validateKey(key))
          .isInstanceOf(IllegalArgumentException.class);
    CanonicalJson.validateKey("run:123");
  }
}
