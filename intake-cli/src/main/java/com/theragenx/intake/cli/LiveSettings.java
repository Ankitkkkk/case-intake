package com.theragenx.intake.cli;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/** Non-secret live settings. Offline commands never load these or access the API key. */
record LiveSettings(ProviderProtocol protocol, String baseUrl, Path fixtures, HttpModelProvider.Limits limits,
                    Duration readTimeout, String effort) {
    static LiveSettings from(Map<String, String> env) {
        var protocol = ProviderProtocol.find(env.getOrDefault("INTAKE_PROVIDER", ProviderProtocol.ANTHROPIC.id));
        String effort = env.getOrDefault("INTAKE_EFFORT", ClaudeProvider.DEFAULT_EFFORT);
        if (protocol == ProviderProtocol.ANTHROPIC && !ClaudeProvider.EFFORTS.contains(effort)) {
            throw new IllegalArgumentException("Unsupported INTAKE_EFFORT");
        }
        var defaults = HttpModelProvider.DEFAULT_LIMITS;
        var limits = new HttpModelProvider.Limits(
                positiveInt(env, "INTAKE_REQUESTS_PER_MINUTE", defaults.requestsPerMinute()),
                positiveLong(env, "INTAKE_TOKENS_PER_MINUTE", defaults.tokensPerMinute()),
                positiveLong(env, "INTAKE_TOKENS_PER_DAY", defaults.tokensPerDay()),
                positiveInt(env, "INTAKE_MAX_TOKENS", defaults.outputTokens()));
        int seconds = positiveInt(env, "INTAKE_READ_TIMEOUT_SECONDS",
                Math.toIntExact(HttpModelProvider.DEFAULT_READ_TIMEOUT.toSeconds()));
        return new LiveSettings(protocol, env.getOrDefault(protocol.name() + "_BASE_URL", protocol.baseUrl),
                Path.of(env.getOrDefault("INTAKE_FIXTURES", "fixtures")), limits, Duration.ofSeconds(seconds), effort);
    }

    ModelProvider open(String model, Map<String, String> env) {
        var key = env.get(protocol.name() + "_API_KEY");
        var client = HttpModelProvider.client(baseUrl, HttpModelProvider.DEFAULT_CONNECT_TIMEOUT, readTimeout);
        return switch (protocol) {
            case ANTHROPIC -> new ClaudeProvider(client, model, key, fixtures, limits, effort,
                    Thread::sleep, System::currentTimeMillis);
            case OPENAI -> new OpenAiProvider(client, model, key, fixtures, limits,
                    Thread::sleep, System::currentTimeMillis);
        };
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
