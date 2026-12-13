package com.theragenx.intake.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/** Non-secret live settings. Offline commands never load these or access the API key. */
record LiveSettings(String baseUrl, Path fixtures, ClaudeProvider.Limits limits,
                    Duration readTimeout, String effort) {
    static LiveSettings from(Map<String, String> env) {
        String provider = env.getOrDefault("INTAKE_PROVIDER", ClaudeProvider.PROVIDER_NAME);
        if (!ClaudeProvider.PROVIDER_NAME.equals(provider)) {
            throw new IllegalArgumentException("Unsupported INTAKE_PROVIDER. Available provider: "
                    + ClaudeProvider.PROVIDER_NAME);
        }
        String effort = env.getOrDefault("INTAKE_EFFORT", ClaudeProvider.DEFAULT_EFFORT);
        if (!ClaudeProvider.EFFORTS.contains(effort)) {
            throw new IllegalArgumentException("Unsupported INTAKE_EFFORT");
        }
        var defaults = ClaudeProvider.DEFAULT_LIMITS;
        var limits = new ClaudeProvider.Limits(
                positiveInt(env, "INTAKE_REQUESTS_PER_MINUTE", defaults.requestsPerMinute()),
                positiveLong(env, "INTAKE_TOKENS_PER_MINUTE", defaults.tokensPerMinute()),
                positiveLong(env, "INTAKE_TOKENS_PER_DAY", defaults.tokensPerDay()),
                positiveInt(env, "INTAKE_MAX_TOKENS", defaults.outputTokens()));
        int seconds = positiveInt(env, "INTAKE_READ_TIMEOUT_SECONDS",
                Math.toIntExact(ClaudeProvider.DEFAULT_READ_TIMEOUT.toSeconds()));
        return new LiveSettings(env.getOrDefault("ANTHROPIC_BASE_URL", "https://api.anthropic.com"),
                Path.of(env.getOrDefault("INTAKE_FIXTURES", "fixtures")), limits, Duration.ofSeconds(seconds), effort);
    }

    ModelProvider open(String model, String key) {
        return ClaudeProvider.create(baseUrl, model, key, fixtures, limits,
                ClaudeProvider.DEFAULT_CONNECT_TIMEOUT, readTimeout, effort);
    }

    private static int positiveInt(Map<String, String> env, String name, int fallback) {
        long value = positiveLong(env, name, fallback);
        if (value > Integer.MAX_VALUE) throw new IllegalArgumentException(name + " is too large");
        return (int) value;
    }

    private static long positiveLong(Map<String, String> env, String name, long fallback) {
        if (!env.containsKey(name)) return fallback;
        try {
            long value = Long.parseLong(env.get(name));
            if (value > 0) return value;
        } catch (NumberFormatException ignored) {
            // Report the setting name without exposing the supplied value.
        }
        throw new IllegalArgumentException(name + " must be a positive integer");
    }
}
