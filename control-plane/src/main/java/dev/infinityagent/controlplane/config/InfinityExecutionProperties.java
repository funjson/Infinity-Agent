package dev.infinityagent.controlplane.config;

import dev.infinityagent.execution.model.ExecutionKind;
import dev.infinityagent.execution.sandbox.NetworkPolicy;
import dev.infinityagent.execution.sandbox.SandboxProfile;
import dev.infinityagent.policy.ApprovalMode;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 绑定阶段五受控执行、Worker 连接、审批模式和可信沙箱配置。
 *
 * <p>该配置属于 Infinity 的远程 Worker 工程适配。模型只能选择已注册工具，不能修改
 * Worker 地址、认证凭证或 Sandbox Profile。Approval 与 Sandbox 分别配置，用户批准
 * 也不会扩大沙箱能力。</p>
 */
@ConfigurationProperties("infinity.agent.execution")
public record InfinityExecutionProperties(
        ApprovalMode approvalMode,
        WorkerClient worker,
        String processProfileId,
        String patchProfileId,
        Map<String, Sandbox> sandboxProfiles
) {
    /**
     * 填充安全默认值；真实执行默认关闭，必须由部署方显式启用并配置凭证。
     */
    public InfinityExecutionProperties {
        approvalMode = approvalMode == null ? ApprovalMode.ON_REQUEST : approvalMode;
        worker = worker == null ? WorkerClient.defaults() : worker;
        processProfileId = defaultText(processProfileId, "workspace-write");
        patchProfileId = defaultText(patchProfileId, "workspace-write");
        sandboxProfiles = sandboxProfiles == null ? Map.of() : Map.copyOf(sandboxProfiles);
    }

    /**
     * 校验并返回指定执行类型使用的不可变沙箱配置。
     *
     * @param kind 执行类型
     * @return 控制面和 Worker 必须共同认可的 Sandbox Profile
     */
    public SandboxProfile resolveProfile(ExecutionKind kind) {
        Objects.requireNonNull(kind, "kind 不能为空");
        String profileId = kind == ExecutionKind.APPLY_PATCH ? patchProfileId : processProfileId;
        Sandbox sandbox = sandboxProfiles.get(profileId);
        if (sandbox == null) {
            throw new IllegalStateException("未登记 Sandbox Profile：" + profileId);
        }
        return sandbox.toProfile(profileId);
    }

    /**
     * 在创建真实 Worker 客户端前执行失败关闭校验。
     */
    public void validateEnabledWorker() {
        if (!worker.enabled()) {
            throw new IllegalStateException("Worker 执行未启用");
        }
        worker.validateEnabled();
        resolveProfile(ExecutionKind.PROCESS);
        resolveProfile(ExecutionKind.APPLY_PATCH);
    }

    /**
     * 描述 Control Plane 到独立 Worker 的内部 HTTP 连接。
     *
     * @param enabled 是否注册写工具和远程执行网关
     * @param baseUri Worker 内部服务根地址
     * @param authenticationToken 内部接口认证 Token
     * @param connectTimeout TCP 连接超时
     * @param requestTimeout 单次 HTTP 请求超时
     * @param pollInterval 等待执行终态时的轮询间隔
     * @param maximumResponseBytes 单个 Worker HTTP 响应的最大字节数
     */
    public record WorkerClient(
            boolean enabled,
            URI baseUri,
            String authenticationToken,
            Duration connectTimeout,
            Duration requestTimeout,
            Duration pollInterval,
            Long maximumResponseBytes
    ) {
        /**
         * 规范化可选值；认证 Token 只在启用真实 Worker 时强制校验。
         */
        public WorkerClient {
            baseUri = baseUri == null ? URI.create("http://127.0.0.1:8091") : baseUri;
            authenticationToken = authenticationToken == null ? "" : authenticationToken.trim();
            connectTimeout = positiveOrDefault(connectTimeout, Duration.ofSeconds(5), "connectTimeout");
            requestTimeout = positiveOrDefault(requestTimeout, Duration.ofSeconds(15), "requestTimeout");
            pollInterval = positiveOrDefault(pollInterval, Duration.ofMillis(100), "pollInterval");
            maximumResponseBytes = maximumResponseBytes == null
                    ? 16L * 1024L * 1024L
                    : maximumResponseBytes;
            if (maximumResponseBytes < 1024L || maximumResponseBytes > 64L * 1024L * 1024L) {
                throw new IllegalArgumentException("maximumResponseBytes 必须在 1KiB 到 64MiB 之间");
            }
        }

        /**
         * 返回真实执行默认关闭的客户端配置。
         */
        public static WorkerClient defaults() {
            return new WorkerClient(false, null, "", null, null, null, null);
        }

        /**
         * 校验启用后的地址、凭证与轮询预算。
         */
        public void validateEnabled() {
            String scheme = baseUri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                throw new IllegalArgumentException("Worker baseUri 只允许 HTTP 或 HTTPS");
            }
            if (baseUri.getQuery() != null || baseUri.getFragment() != null) {
                throw new IllegalArgumentException("Worker baseUri 不能包含查询参数或片段");
            }
            if (authenticationToken.length() < 24) {
                throw new IllegalArgumentException("Worker authenticationToken 至少需要 24 个字符");
            }
            if (pollInterval.compareTo(requestTimeout) >= 0) {
                throw new IllegalArgumentException("Worker pollInterval 必须小于 requestTimeout");
            }
        }
    }

    /**
     * 描述一个由部署方审核并在 Worker 侧同名登记的 Sandbox Profile。
     *
     * @param containerImage 固定容器镜像
     * @param runAsUserId 容器内非 root UID
     * @param runAsGroupId 容器内非 root GID
     * @param workspaceWritable 是否允许写工作区
     * @param rootFilesystemReadOnly 是否只读挂载容器根文件系统
     * @param networkPolicy 出站网络策略
     * @param pidLimit 进程数量上限
     * @param memoryBytes 内存上限
     * @param cpuLimit CPU 上限
     * @param temporaryStorageBytes 临时存储上限
     * @param maximumInputBytes 单次标准输入或补丁协议载荷上限
     * @param maximumOutputBytes 输出字节上限
     * @param allowedEnvironmentVariables 可传递的环境变量白名单
     */
    public record Sandbox(
            String containerImage,
            int runAsUserId,
            int runAsGroupId,
            boolean workspaceWritable,
            boolean rootFilesystemReadOnly,
            NetworkPolicy networkPolicy,
            int pidLimit,
            long memoryBytes,
            double cpuLimit,
            long temporaryStorageBytes,
            long maximumInputBytes,
            long maximumOutputBytes,
            Set<String> allowedEnvironmentVariables
    ) {
        /**
         * 校验必要配置，完整资源边界校验委托给领域对象。
         */
        public Sandbox {
            Objects.requireNonNull(networkPolicy, "networkPolicy 不能为空");
            allowedEnvironmentVariables = allowedEnvironmentVariables == null
                    ? Set.of()
                    : Set.copyOf(allowedEnvironmentVariables);
        }

        /**
         * 转换为跨进程共享的不可变 Sandbox Profile。
         *
         * @param profileId 配置映射键
         * @return 经过领域约束校验的沙箱配置
         */
        public SandboxProfile toProfile(String profileId) {
            return new SandboxProfile(
                    profileId,
                    containerImage,
                    runAsUserId,
                    runAsGroupId,
                    workspaceWritable,
                    rootFilesystemReadOnly,
                    networkPolicy,
                    pidLimit,
                    memoryBytes,
                    cpuLimit,
                    temporaryStorageBytes,
                    maximumInputBytes,
                    maximumOutputBytes,
                    allowedEnvironmentVariables
            );
        }
    }

    /**
     * 返回非空配置值或默认值。
     */
    private static String defaultText(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    /**
     * 返回正时长或默认值，并拒绝显式配置的非正预算。
     */
    private static Duration positiveOrDefault(
            Duration value,
            Duration defaultValue,
            String field
    ) {
        Duration resolved = value == null ? defaultValue : value;
        if (resolved.isZero() || resolved.isNegative()) {
            throw new IllegalArgumentException(field + " 必须为正数");
        }
        return resolved;
    }
}
