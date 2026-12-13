package com.theragenx.intake.cli;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;

import java.io.IOException;

@SpringBootConfiguration(proxyBeanMethods = false)
public class IntakeCli {
    public static void main(String[] args) {
        var application = new SpringApplicationBuilder(IntakeCli.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false);
        try (var context = application.run(args)) {
            context.getBean(TrialCommand.class).run(context.getBean(ApplicationArguments.class));
        } catch (IllegalArgumentException | IllegalStateException | IOException failure) {
            String message = failure.getMessage();
            System.err.println("Intake: " + (message == null ? failure.getClass().getSimpleName()
                    : message.lines().findFirst().orElse("Command failed")));
            System.exit(1);
        }
    }

    @Bean
    TrialCommand trialCommand() {
        return new TrialCommand(model -> LiveSettings.from(System.getenv())
                .open(model, System.getenv("ANTHROPIC_API_KEY")));
    }
}
