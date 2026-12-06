package com.resourcemagnate.app.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import org.hibernate.type.format.jackson.JacksonJsonFormatMapper;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class JacksonConfig {

    @Bean
    public ObjectMapper objectMapper() {
        return new ObjectMapper().findAndRegisterModules()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    @Bean
    public HibernatePropertiesCustomizer exactJsonFormatMapper(ObjectMapper objectMapper) {
        // JSONB replay data must not pass through a double on a later DB read.
        return properties -> properties.put("hibernate.type.json_format_mapper",
                new JacksonJsonFormatMapper(objectMapper));
    }
}
