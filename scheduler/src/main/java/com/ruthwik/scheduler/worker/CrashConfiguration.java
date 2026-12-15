package com.ruthwik.scheduler.worker;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("benchmark")
@EnableConfigurationProperties(CrashProperties.class)
public class CrashConfiguration {}
