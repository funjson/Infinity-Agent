package dev.infinityagent.worker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 启动与 Control Plane 进程隔离的 Infinity Agent 执行 Worker。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class InfinityWorkerApplication {
    /**
     * 启动 Worker HTTP 服务和 Docker 执行网关。
     *
     * @param arguments 命令行参数
     */
    public static void main(String[] arguments) {
        SpringApplication.run(InfinityWorkerApplication.class, arguments);
    }
}
