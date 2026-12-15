package dev.superengineer.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.jackson.JacksonMcpJsonMapper;
import org.springaicommunity.mcp.method.tool.utils.JsonParser;
import org.springframework.ai.mcp.customizer.McpSyncServerCustomizer;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerObjectMapperAutoConfiguration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@SpringBootApplication
public class McpServerApplication {

    @Bean(defaultCandidate = false)
    ObjectMapper mcpServerObjectMapper() {
        // The transport and annotated tool binding each use their own mapper.
        JsonParser.getObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        return new McpServerObjectMapperAutoConfiguration().mcpServerObjectMapper()
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .setDefaultPropertyInclusion(
                        JsonInclude.Value.construct(JsonInclude.Include.NON_NULL, JsonInclude.Include.ALWAYS));
    }

    @Bean
    @Primary
    McpSyncServerCustomizer preserveToolArguments(@Qualifier("mcpServerObjectMapper") ObjectMapper mapper) {
        return server -> server.immediateExecution(true).jsonMapper(new JacksonMcpJsonMapper(mapper));
    }

    public static void main(String[] args) {
        SpringApplication.run(McpServerApplication.class, args);
    }
}
