package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

class InstagramWebhookSecretConfigurationTest {
    @Test void instagramLoginWebhookUsesProductSecretFromActualApplicationYaml() {
        var environment = applicationEnvironment()
                .withProperty("IG_APP_SECRET", "synthetic-instagram-login-secret")
                .withProperty("META_APP_SECRET", "different-synthetic-parent-secret");

        assertThat(environment.getProperty("smarttijara.instagram.webhook-app-secret"))
                .isEqualTo("synthetic-instagram-login-secret");
        assertThat(environment.getProperty("smarttijara.instagram.client-secret"))
                .isEqualTo("synthetic-instagram-login-secret");
    }

    @Test void missingProductSecretDoesNotFallBackToParentMetaSecret() {
        var environment = applicationEnvironment()
                .withProperty("META_APP_SECRET", "synthetic-parent-secret");

        assertThat(environment.getProperty("smarttijara.instagram.webhook-app-secret")).isEmpty();
    }

    private static MockEnvironment applicationEnvironment() {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yml"));
        var environment = new MockEnvironment();
        environment.getPropertySources().addLast(new PropertiesPropertySource("applicationYaml", yaml.getObject()));
        return environment;
    }
}
