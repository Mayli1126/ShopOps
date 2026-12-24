package com.shopops.common.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI shopOpsOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("ShopOps Java API")
                        .version("2.1")
                        .description("ShopOps v2.1 Java backend skeleton. Contract baseline: specs/openapi/shopops-java.json (T00)."))
                .servers(List.of(new Server().url("/")));
    }
}
