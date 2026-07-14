package com.poc.insights;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

@SpringBootApplication
public class InsightsApplication {

    public static void main(String[] args) {
        SpringApplication.run(InsightsApplication.class, args);
    }

    /** Catalog datasource: full read/write on the semantic catalog schema. */
    @Bean
    @Primary
    public DataSource catalogDataSource(
            @Value("${app.db.url}") String url,
            @Value("${app.db.user}") String user,
            @Value("${app.db.password}") String password) {
        return DataSourceBuilder.create().url(url).username(user).password(password).build();
    }

    /**
     * Data-layer datasource: connects with the least-privilege read-only role.
     * In production this points at SQL Server / Hive Thrift; in the POC it is the
     * same Postgres instance under the insights_ro role (SELECT on datalayer only).
     */
    @Bean
    @Qualifier("dataLayer")
    public DataSource dataLayerDataSource(
            @Value("${app.db.url}") String url,
            @Value("${app.datalayer.user}") String user,
            @Value("${app.datalayer.password}") String password) {
        return DataSourceBuilder.create().url(url).username(user).password(password).build();
    }

    @Bean
    @Primary
    public JdbcTemplate catalogJdbc(DataSource catalogDataSource) {
        return new JdbcTemplate(catalogDataSource);
    }

    @Bean
    @Qualifier("dataLayerJdbc")
    public JdbcTemplate dataLayerJdbc(@Qualifier("dataLayer") DataSource dataLayerDataSource) {
        JdbcTemplate t = new JdbcTemplate(dataLayerDataSource);
        t.setQueryTimeout(30); // NFR: statement timeout on every data-layer call
        t.setMaxRows(500);     // NFR: row cap
        return t;
    }

    @Bean
    public RestClient extractorClient(@Value("${app.extractor.url}") String baseUrl) {
        return RestClient.builder().baseUrl(baseUrl).build();
    }
}
