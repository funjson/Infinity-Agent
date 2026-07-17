package dev.infinityagent.controlplane;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 启动 Infinity Agent 控制面的 Spring Boot 4 应用。
 */
@SpringBootApplication(scanBasePackages = "dev.infinityagent")
public class InfinityAgentApplication {
    /**
     * 启动 Infinity Agent Spring Boot 控制面。
     */
    public static void main(String[] args) {
        SpringApplication.run(InfinityAgentApplication.class, args);
    }
}
