package com.theragenx.intake.cli;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LiveSettingsTest {
    @Test void usesDefaultsThatAllowLongerReports() {
        var settings = LiveSettings.from(Map.of());
        assertEquals("https://api.anthropic.com", settings.baseUrl());
        assertEquals(Path.of("fixtures"), settings.fixtures());
        assertEquals(32000, settings.limits().outputTokens());
        assertEquals(Duration.ofMinutes(10), settings.readTimeout());
        assertEquals("medium", settings.effort());
    }

    @Test void supportsTuningAndDoesNotRetainCredentials() {
        var settings = LiveSettings.from(Map.of(
                "INTAKE_PROVIDER", "anthropic",
                "ANTHROPIC_API_KEY", "dummy-key",
                "ANTHROPIC_BASE_URL", "http://localhost:8080",
                "INTAKE_FIXTURES", "demo",
                "INTAKE_REQUESTS_PER_MINUTE", "3",
                "INTAKE_TOKENS_PER_MINUTE", "45000",
                "INTAKE_TOKENS_PER_DAY", "456000",
                "INTAKE_MAX_TOKENS", "12000",
                "INTAKE_READ_TIMEOUT_SECONDS", "450",
                "INTAKE_EFFORT", "low"));
        assertEquals("http://localhost:8080", settings.baseUrl());
        assertEquals(Path.of("demo"), settings.fixtures());
        assertEquals(new ClaudeProvider.Limits(3, 45000, 456000, 12000), settings.limits());
        assertEquals(Duration.ofSeconds(450), settings.readTimeout());
        assertEquals("low", settings.effort());
        assertFalse(settings.toString().contains("dummy-key"));
    }

    @Test void chatCompletionsSelectsItsOwnEndpointAndCredential() {
        var settings = LiveSettings.from(Map.of(
                "INTAKE_PROVIDER", "openai",
                "ANTHROPIC_BASE_URL", "http://localhost:9001",
                "OPENAI_BASE_URL", "http://localhost:9002/v1"));
        assertEquals("http://localhost:9002/v1", settings.baseUrl());
        assertThrows(IllegalArgumentException.class,
                () -> settings.open("model", Map.of("ANTHROPIC_API_KEY", "other-key")));
        assertThrows(IllegalArgumentException.class,
                () -> settings.open(null, Map.of("OPENAI_API_KEY", "stub")));
        assertEquals("openai/demo", settings.open("demo", Map.of("OPENAI_API_KEY", "stub")).modelId());
    }

    @Test void rejectsBadSettingsBeforeSendingAnything() {
        for (var setting : Map.of("INTAKE_PROVIDER", "unknown", "INTAKE_READ_TIMEOUT_SECONDS", "0",
                "INTAKE_TOKENS_PER_DAY", "-1", "INTAKE_EFFORT", "typo",
                "INTAKE_REQUESTS_PER_MINUTE", "three", "INTAKE_MAX_TOKENS", "99999999999").entrySet()) {
            var failure = assertThrows(IllegalArgumentException.class, () ->
                    LiveSettings.from(Map.of(setting.getKey(), setting.getValue())));
            assertTrue(failure.getMessage().contains(setting.getKey()));
        }
    }
}
