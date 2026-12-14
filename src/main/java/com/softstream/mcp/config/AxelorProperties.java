package com.softstream.mcp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("axelor")
public record AxelorProperties(String baseUrl, String username, String password, int timeoutSeconds) {}
