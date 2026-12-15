package com.ruthwik.receiver.notification;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("benchmark")
@EnableConfigurationProperties(BenchmarkProperties.class)
public class BenchmarkConfiguration {}
