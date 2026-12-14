package dev.superengineer.platform;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.actuate.autoconfigure.security.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.security.oauth2.server.servlet.OAuth2AuthorizationServerAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

// org.kie and org.drools hold the beans that jBPM provides and generates at build time.
// ProcessesHealthIndicator is left out: it requires a bean that jBPM only generates once
// there is at least one BPMN file, so an empty box would fail to start.
@SpringBootConfiguration
// BoxOAuth installs its own security chains for OAuth routes. The platform API keeps its existing filters.
@EnableAutoConfiguration(exclude = {SecurityAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class,
        ManagementWebSecurityAutoConfiguration.class, OAuth2AuthorizationServerAutoConfiguration.class})
@ComponentScan(
        basePackages = {"dev.superengineer", "org.kie.kogito", "org.drools"},
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.REGEX,
                pattern = "org\\.kie\\.kogito\\.process\\.ProcessesHealthIndicator"))
public class PlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(PlatformApplication.class, args);
    }
}
