package com.theragenx.intake.cli;

import org.springframework.boot.Banner;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;

import java.nio.file.Path;

@SpringBootConfiguration(proxyBeanMethods = false)
public class IntakeCli {
    public static void main(String[] args) {
        new SpringApplicationBuilder(IntakeCli.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .run(args).close();
    }

    @Bean
    TrialCommand trialCommand() {
        return new TrialCommand(model -> ClaudeProvider.create(
                System.getenv().getOrDefault("ANTHROPIC_BASE_URL", "https://api.anthropic.com"),
                model, System.getenv("ANTHROPIC_API_KEY"),
                Path.of(System.getenv().getOrDefault("INTAKE_FIXTURES", "fixtures"))));
    }
}
