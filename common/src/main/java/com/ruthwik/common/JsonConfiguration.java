package com.ruthwik.common;

import com.fasterxml.jackson.databind.DeserializationFeature;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Preserve decimal digits at the parser boundary, before canonicalization or hashing. */
@Configuration
public class JsonConfiguration {
  @Bean
  public Jackson2ObjectMapperBuilderCustomizer exactJsonNumbers() {
    return builder ->
        builder.featuresToEnable(
            DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS,
            DeserializationFeature.USE_BIG_INTEGER_FOR_INTS);
  }
}
