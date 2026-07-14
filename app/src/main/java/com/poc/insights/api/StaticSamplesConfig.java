package com.poc.insights.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Serves the bundled sample files so the demo UI can self-ingest them. */
@Configuration
class StaticSamplesConfig implements WebMvcConfigurer {

    @Value("${app.samples.dir:./samples}")
    private String samplesDir;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/samples/**")
                .addResourceLocations("file:" + (samplesDir.endsWith("/") ? samplesDir : samplesDir + "/"));
    }
}
