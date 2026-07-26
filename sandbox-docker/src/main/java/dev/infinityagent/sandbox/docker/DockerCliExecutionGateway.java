package dev.infinityagent.sandbox.docker;

import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.execution.ExecutionGateway;
import dev.infinityagent.execution.ExecutionGatewayException;
import dev.infinityagent.execution.model.ExecutionControl;
import dev.infinityagent.execution.model.ExecutionFailureKind;
import dev.infinityagent.execution.model.ExecutionReceipt;
import dev.infinityagent.execution.model.ExecutionRequest;
import dev.infinityagent.execution.model.ExecutionResult;
import dev.infinityagent.execution.model.ExecutionStatus;
import dev.infinityagent.execution.model.ExecutionStatusSnapshot;
import dev.infinityagent.execution.patch.AppliedPatchDelta;
import dev.infinityagent.execution.patch.PatchExecutionRequest;
import dev.infinityagent.execution.patch.PatchFileMutation;
import dev.infinityagent.execution.process.ProcessExecutionRequest;
import dev.infinityagent.execution.sandbox.NetworkPolicy;
import dev.infinityagent.execution.sandbox.SandboxProfile;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;
import dev.infinityagent.sandbox.docker.protocol.PatchMutationCodec;
import dev.infinityagent.sandbox.docker.support.BoundedOutputCollector;
import dev.infinityagent.sandbox.docker.support.BoundedOutputCollector.CollectedOutput;
import dev.infinityagent.sandbox.docker.support.WorkspaceMountProtector;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 仅供独立 Worker 使用的固定参数 Docker CLI 执行网关。
 *
 * <p>模型命令只作为容器内 argv 出现在 {@code docker run IMAGE program args...} 之后，
 * 不经过宿主机 Shell。Control Plane 不得实例化本类；它应通过 Worker RPC 使用
 * {@link ExecutionGateway}。</p>
 */
public final class DockerCliExecutionGateway implements ExecutionGateway, AutoCloseable {
    private static final int PATCH_PRECONDITION_EXIT = 20;
    private static final int PATCH_UNKNOWN_EXIT = 21;

    private final DockerSandboxConfig config;
    private final DockerWorkspaceResolver workspaceResolver;
    private final Map<String, ManagedExecution> executions;
    private final ConcurrentLinkedDeque<TerminalReference> terminalOrder;
    private final AtomicInteger retainedTerminalCount;
    private final Object retentionMonitor;
    private final ExecutorService executor;
    private final InfinityLogger logger;

    /**
     * 创建 Worker 本地 Docker 网关。
     *
     * @param config 可信 Docker 部署配置
     * @param workspaceResolver 逻辑工作区注册表
     */
    public DockerCliExecutionGateway(
            DockerSandboxConfig config,
            DockerWorkspaceResolver workspaceResolver
    ) {
        this.config = Objects.requireNonNull(config, "config 不能为空");
        this.workspaceResolver = Objects.requireNonNull(workspaceResolver, "workspaceResolver 不能为空");
        this.executions = new ConcurrentHashMap<>();
        this.terminalOrder = new ConcurrentLinkedDeque<>();
        this.retainedTerminalCount = new AtomicInteger();
        this.retentionMonitor = new Object();
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        this.logger = InfinityLogger.getLogger(DockerCliExecutionGateway.class);
    }

    /**
     * 幂等登记执行并异步启动 Docker 容器。
     */
    @Override
    public ExecutionReceipt dispatch(ExecutionRequest request) {
        Objects.requireNonNull(request, "request 不能为空");
        String fingerprint = requestFingerprint(request);
        String executionId = request.identity().executionId();
        ManagedExecution candidate = new ManagedExecution(request, fingerprint);
        ManagedExecution existing = executions.putIfAbsent(executionId, candidate);
        ManagedExecution selected = existing == null ? candidate : existing;
        if (!selected.requestFingerprint.equals(fingerprint)) {
            throw failure(
                    ExecutionFailureKind.INVALID_REQUEST,
                    "EXECUTION_ID_CONFLICT",
                    "相同 executionId 对应了不同请求"
            );
        }
        if (existing == null) {
            selected.future = executor.submit(() -> run(selected));
        }
        return new ExecutionReceipt(
                executionId,
                selected.status.get(),
                config.workerId(),
                request.sandboxProfile().fingerprint(),
                selected.acceptedAt
        );
    }

    /**
     * 查询内存执行注册表中的最新确定状态。
     */
    @Override
    public ExecutionStatusSnapshot status(String executionId) {
        ManagedExecution execution = requireExecution(executionId);
        return new ExecutionStatusSnapshot(
                executionId,
                execution.status.get(),
                Instant.now(),
                execution.startedAt,
                execution.completedAt
        );
    }

    /**
     * 等待终态，同时持续观察 Agent 取消信号。
     */
    @Override
    public ExecutionResult await(
            String executionId,
            Duration waitTimeout,
            CancellationSignal cancellationSignal
    ) {
        Objects.requireNonNull(waitTimeout, "waitTimeout 不能为空");
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        ManagedExecution execution = requireExecution(executionId);
        long deadline = System.nanoTime() + waitTimeout.toNanos();
        while (true) {
            if (cancellationSignal.isCancellationRequested() || Thread.currentThread().isInterrupted()) {
                control(executionId, ExecutionControl.INTERRUPT);
                throw new CancellationRequestedException();
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw failure(
                        ExecutionFailureKind.TIMEOUT,
                        "WORKER_AWAIT_TIMEOUT",
                        "等待 Worker 结果超时"
                );
            }
            try {
                return execution.result.get(Math.min(TimeUnit.NANOSECONDS.toMillis(remaining), 200L), TimeUnit.MILLISECONDS);
            } catch (TimeoutException pending) {
                // 短轮询只用于及时观察 Agent 取消，不改变 Worker 内部执行超时。
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                control(executionId, ExecutionControl.INTERRUPT);
                throw new CancellationRequestedException();
            } catch (ExecutionException impossible) {
                throw failure(
                        ExecutionFailureKind.UNKNOWN,
                        "WORKER_RESULT_BROKEN",
                        "Worker 结果通道异常",
                        impossible.getCause()
                );
            }
        }
    }

    /**
     * 使用固定 Docker 子命令中断或强制删除指定容器。
     */
    @Override
    public void control(String executionId, ExecutionControl control) {
        Objects.requireNonNull(control, "control 不能为空");
        ManagedExecution execution = requireExecution(executionId);
        if (execution.status.get().terminal()) {
            return;
        }
        execution.requestedControl.set(control);
        if (execution.status.get() == ExecutionStatus.ACCEPTED) {
            // 容器尚未跨过启动边界；run() 会观察标记并在启动前收口取消。
            return;
        }
        List<String> command = switch (control) {
            case INTERRUPT -> List.of(
                    config.dockerBinary(),
                    "kill",
                    "--signal=INT",
                    execution.containerName
            );
            case TERMINATE -> List.of(
                    config.dockerBinary(),
                    "rm",
                    "--force",
                    execution.containerName
            );
        };
        long deadline = System.nanoTime() + config.controlTimeout().toNanos();
        while (true) {
            try {
                Process process = new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .start();
                // 控制命令输出不包含业务价值，持续排空并丢弃，避免缓冲区阻塞。
                CompletableFuture<Void> drain = CompletableFuture.runAsync(() -> drainQuietly(process), executor);
                boolean exited = process.waitFor(config.controlTimeout().toMillis(), TimeUnit.MILLISECONDS);
                if (!exited) {
                    process.destroyForcibly();
                    drain.cancel(true);
                    throw failure(
                            ExecutionFailureKind.TRANSPORT,
                            "DOCKER_CONTROL_TIMEOUT",
                            "Docker 控制命令超时"
                    );
                }
                if (!awaitVoid(drain, config.ioDrainTimeout())) {
                    throw failure(
                            ExecutionFailureKind.TRANSPORT,
                            "DOCKER_CONTROL_OUTPUT_TIMEOUT",
                            "Docker 控制命令输出排空超时"
                    );
                }
                if (process.exitValue() == 0 || execution.status.get().terminal()) {
                    return;
                }
                // docker run 已启动但容器名称可能尚未登记，短暂重试关闭这个竞态窗口。
                if (System.nanoTime() >= deadline) {
                    throw failure(
                            ExecutionFailureKind.TRANSPORT,
                            "DOCKER_CONTROL_FAILED",
                            "Docker 控制命令未找到活动容器"
                    );
                }
                Thread.sleep(50L);
            } catch (IOException ioFailure) {
                throw failure(
                        ExecutionFailureKind.TRANSPORT,
                        "DOCKER_CONTROL_FAILED",
                        "Docker 控制命令启动失败",
                        ioFailure
                );
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationRequestedException();
            }
        }
    }

    /**
     * 终止仍在运行的容器并关闭虚拟线程执行器。
     */
    @Override
    public void close() {
        for (ManagedExecution execution : executions.values()) {
            if (!execution.status.get().terminal()) {
                try {
                    control(execution.request.identity().executionId(), ExecutionControl.TERMINATE);
                } catch (RuntimeException ignored) {
                    // close 是最后防线；状态仍由原执行线程收口为 UNKNOWN。
                }
            }
        }
        executor.close();
    }

    /**
     * 启动 Docker、持续排空输出并构造确定终态。
     */
    private void run(ManagedExecution execution) {
        ExecutionRequest request = execution.request;
        AgentLogContext context = logContext(request);
        // request.timeout 覆盖准入扫描、Docker 启动、stdin 写入、进程运行和输出排空，
        // 避免把每个阶段各自计时后使一次执行无限放大。
        long deadlineNanos = deadlineAfter(request.timeout());
        List<Path> temporaryFiles = List.of();
        Process dockerProcess = null;
        try {
            if (execution.requestedControl.get() != null) {
                ExecutionResult cancelled = terminalResult(
                        execution,
                        ExecutionStatus.CANCELLED,
                        null,
                        emptyOutput(),
                        emptyOutput(),
                        ExecutionFailureKind.CANCELLED,
                        "EXECUTION_CANCELLED_BEFORE_DISPATCH",
                        null
                );
                complete(execution, cancelled, context);
                return;
            }
            Path workspaceRoot = trustedWorkspaceRoot(request.workspaceId());
            DockerInvocation invocation = buildInvocation(request, workspaceRoot, deadlineNanos);
            temporaryFiles = invocation.temporaryFiles();
            ensureBeforeDeadline(deadlineNanos);
            if (execution.requestedControl.get() != null) {
                ExecutionResult cancelled = terminalResult(
                        execution,
                        ExecutionStatus.CANCELLED,
                        null,
                        emptyOutput(),
                        emptyOutput(),
                        ExecutionFailureKind.CANCELLED,
                        "EXECUTION_CANCELLED_BEFORE_DISPATCH",
                        null
                );
                complete(execution, cancelled, context);
                return;
            }
            execution.status.set(ExecutionStatus.RUNNING);
            execution.startedAt = Instant.now();
            dockerProcess = new ProcessBuilder(invocation.command()).start();
            execution.dockerProcess = dockerProcess;
            logger.info(
                    "infinity.agent.sandbox.started",
                    context,
                    "executionId=" + request.identity().executionId() + " kind=" + request.kind()
            );

            Process activeProcess = dockerProcess;
            CompletableFuture<CollectedOutput> stdout = CompletableFuture.supplyAsync(
                    () -> collect(activeProcess.getInputStream(), request.sandboxProfile().maximumOutputBytes()),
                    executor
            );
            CompletableFuture<CollectedOutput> stderr = CompletableFuture.supplyAsync(
                    () -> collect(activeProcess.getErrorStream(), request.sandboxProfile().maximumOutputBytes()),
                    executor
            );
            CompletableFuture<Void> stdin = CompletableFuture.runAsync(
                    () -> writeInput(activeProcess, invocation.standardInput()),
                    executor
            );

            boolean exited = activeProcess.waitFor(remainingMillis(deadlineNanos), TimeUnit.MILLISECONDS);
            if (!exited) {
                execution.requestedControl.set(ExecutionControl.TERMINATE);
                boolean terminated = terminateContainerQuietly(execution);
                activeProcess.destroyForcibly();
                stdin.cancel(true);
                CollectedOutputs collected = collectAfterStop(stdout, stderr);
                if (!collected.complete()) {
                    closeProcessStreams(activeProcess);
                }
                boolean certainTimeout = terminated && collected.complete();
                ExecutionResult result = terminalResult(
                        execution,
                        certainTimeout ? ExecutionStatus.TIMED_OUT : ExecutionStatus.UNKNOWN,
                        null,
                        collected.stdout(),
                        collected.stderr(),
                        certainTimeout ? ExecutionFailureKind.TIMEOUT : ExecutionFailureKind.UNKNOWN,
                        certainTimeout ? "EXECUTION_TIMEOUT" : "DOCKER_OUTCOME_UNKNOWN",
                        null
                );
                complete(execution, result, context);
                return;
            }

            boolean inputComplete = awaitInput(stdin, deadlineNanos);
            CollectedOutputs collected = collectBeforeDeadline(stdout, stderr, deadlineNanos);
            if (!inputComplete || !collected.complete()) {
                closeProcessStreams(activeProcess);
                ExecutionResult unknown = terminalResult(
                        execution,
                        ExecutionStatus.UNKNOWN,
                        activeProcess.exitValue(),
                        collected.stdout(),
                        collected.stderr(),
                        ExecutionFailureKind.UNKNOWN,
                        inputComplete ? "DOCKER_OUTPUT_INCOMPLETE" : "DOCKER_INPUT_INCOMPLETE",
                        null
                );
                complete(execution, unknown, context);
                return;
            }
            CollectedOutput stdoutValue = collected.stdout();
            CollectedOutput stderrValue = collected.stderr();
            ExecutionResult result = classifyExit(execution, activeProcess.exitValue(), stdoutValue, stderrValue);
            complete(execution, result, context);
        } catch (IOException startFailure) {
            ExecutionResult result = terminalResult(
                    execution,
                    dockerProcess == null ? ExecutionStatus.FAILED : ExecutionStatus.UNKNOWN,
                    null,
                    emptyOutput(),
                    emptyOutput(),
                    dockerProcess == null ? ExecutionFailureKind.TRANSPORT : ExecutionFailureKind.UNKNOWN,
                    dockerProcess == null ? "DOCKER_START_FAILED" : "DOCKER_OUTCOME_UNKNOWN",
                    null
            );
            complete(execution, result, context);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            boolean terminated = dockerProcess == null || terminateContainerQuietly(execution);
            ExecutionResult result = terminalResult(
                    execution,
                    execution.requestedControl.get() == null || !terminated
                            ? ExecutionStatus.UNKNOWN
                            : ExecutionStatus.CANCELLED,
                    null,
                    emptyOutput(),
                    emptyOutput(),
                    execution.requestedControl.get() == null || !terminated
                            ? ExecutionFailureKind.UNKNOWN
                            : ExecutionFailureKind.CANCELLED,
                    execution.requestedControl.get() == null || !terminated
                            ? "DOCKER_OUTCOME_UNKNOWN"
                            : "EXECUTION_CANCELLED",
                    null
            );
            complete(execution, result, context);
        } catch (ExecutionGatewayException gatewayFailure) {
            ExecutionStatus preDispatchStatus = gatewayFailure.failureKind() == ExecutionFailureKind.TIMEOUT
                    ? ExecutionStatus.TIMED_OUT
                    : ExecutionStatus.FAILED;
            ExecutionResult result = terminalResult(
                    execution,
                    dockerProcess == null ? preDispatchStatus : ExecutionStatus.UNKNOWN,
                    null,
                    emptyOutput(),
                    emptyOutput(),
                    dockerProcess == null
                            ? gatewayFailure.failureKind()
                            : ExecutionFailureKind.UNKNOWN,
                    dockerProcess == null
                            ? gatewayFailure.failureCode()
                            : "DOCKER_OUTCOME_UNKNOWN",
                    null
            );
            complete(execution, result, context);
        } catch (RuntimeException unexpected) {
            boolean dispatched = dockerProcess != null;
            if (dispatched) {
                terminateContainerQuietly(execution);
            }
            ExecutionResult result = terminalResult(
                    execution,
                    dispatched ? ExecutionStatus.UNKNOWN : ExecutionStatus.FAILED,
                    null,
                    emptyOutput(),
                    emptyOutput(),
                    dispatched ? ExecutionFailureKind.UNKNOWN : ExecutionFailureKind.TRANSPORT,
                    dispatched ? "DOCKER_OUTCOME_UNKNOWN" : "WORKER_INTERNAL_FAILURE",
                    null
            );
            complete(execution, result, context);
        } finally {
            for (Path temporaryFile : temporaryFiles) {
                try {
                    Files.deleteIfExists(temporaryFile);
                } catch (IOException ignored) {
                    logger.warn(
                            "infinity.agent.sandbox.temporary_cleanup_failed",
                            context,
                            "executionId=" + request.identity().executionId()
                    );
                }
            }
        }
    }

    /**
     * 根据请求构造固定 Docker CLI 参数及 stdin 载荷。
     */
    private DockerInvocation buildInvocation(
            ExecutionRequest request,
            Path workspaceRoot,
            long deadlineNanos
    ) throws IOException {
        SandboxProfile profile = request.sandboxProfile();
        List<String> command = new ArrayList<>();
        command.add(config.dockerBinary());
        command.add("run");
        command.add("--rm");
        command.add("--name");
        command.add(containerName(request.identity().executionId()));
        command.add("--user");
        command.add(profile.runAsUserId() + ":" + profile.runAsGroupId());
        command.add("--cap-drop=ALL");
        command.add("--security-opt=no-new-privileges");
        command.add("--pids-limit=" + profile.pidLimit());
        command.add("--memory=" + profile.memoryBytes());
        command.add("--cpus=" + profile.cpuLimit());
        command.add("--tmpfs");
        command.add("/tmp:rw,noexec,nosuid,size=" + profile.temporaryStorageBytes());
        if (profile.rootFilesystemReadOnly()) {
            command.add("--read-only");
        }
        addNetwork(command, profile);
        command.add("--volume");
        command.add(workspaceRoot + ":/workspace:" + (profile.workspaceWritable() ? "rw" : "ro"));
        List<Path> temporaryFiles = new ArrayList<>(
                new WorkspaceMountProtector(
                        config.workspaceProtectionMaxEntries(),
                        config.workspaceProtectionMaxDepth(),
                        config.workspaceProtectionMaxPaths()
                ).protect(command, workspaceRoot, deadlineNanos)
        );
        command.add("--workdir");
        command.add(containerWorkingDirectory(request.workingDirectory()));

        byte[] input;
        try {
            if (request instanceof ProcessExecutionRequest process) {
                Path environmentFile = addEnvironmentFile(command, process.environment());
                if (environmentFile != null) {
                    temporaryFiles.add(environmentFile);
                }
                command.add(profile.containerImage());
                command.add(process.program());
                command.addAll(process.arguments());
                input = process.standardInput();
            } else if (request instanceof PatchExecutionRequest patch) {
                command.add(profile.containerImage());
                command.add(config.patchEntrypoint());
                BoundedPayloadOutputStream encoded = new BoundedPayloadOutputStream(profile.maximumInputBytes());
                try {
                    PatchMutationCodec.write(encoded, patch.mutations());
                } catch (PayloadLimitException limitExceeded) {
                    throw failure(
                            ExecutionFailureKind.INVALID_REQUEST,
                            "EXECUTION_INPUT_LIMIT_EXCEEDED",
                            "补丁协议载荷超过 Sandbox Profile 输入上限",
                            limitExceeded
                    );
                }
                input = encoded.toByteArray();
            } else {
                throw new IOException("不支持的执行请求类型");
            }
            if (input.length > profile.maximumInputBytes()) {
                throw failure(
                        ExecutionFailureKind.INVALID_REQUEST,
                        "EXECUTION_INPUT_LIMIT_EXCEEDED",
                        "执行标准输入超过 Sandbox Profile 上限"
                );
            }
        } catch (IOException | RuntimeException buildFailure) {
            temporaryFiles.forEach(DockerCliExecutionGateway::deleteTemporaryQuietly);
            throw buildFailure;
        }
        return new DockerInvocation(List.copyOf(command), input, List.copyOf(temporaryFiles));
    }

    /** 根据独立网络策略添加固定网络参数。 */
    private void addNetwork(List<String> command, SandboxProfile profile) {
        if (profile.networkPolicy() == NetworkPolicy.NONE) {
            command.add("--network=none");
            return;
        }
        if (config.allowlistNetworkName().isBlank()) {
            throw failure(
                    ExecutionFailureKind.SANDBOX_DENIED,
                    "ALLOWLIST_NETWORK_UNAVAILABLE",
                    "Worker 未配置白名单代理网络"
            );
        }
        command.add("--network=" + config.allowlistNetworkName());
    }

    /**
     * 使用临时 env-file 传递白名单环境变量，避免 Secret 出现在 Docker 命令参数中。
     */
    private static Path addEnvironmentFile(List<String> command, Map<String, String> environment) throws IOException {
        if (environment.isEmpty()) {
            return null;
        }
        Path file = Files.createTempFile("infinity-worker-env-", ".list");
        List<String> lines = environment.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .toList();
        try {
            Files.write(
                    file,
                    lines,
                    StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
            );
            command.add("--env-file");
            command.add(file.toAbsolutePath().toString());
            return file;
        } catch (IOException failure) {
            deleteTemporaryQuietly(file);
            throw failure;
        }
    }

    /**
     * 根据退出码和请求类别区分确定失败与结果不明。
     */
    private ExecutionResult classifyExit(
            ManagedExecution execution,
            int exitCode,
            CollectedOutput stdout,
            CollectedOutput stderr
    ) {
        ExecutionControl requested = execution.requestedControl.get();
        if (requested != null) {
            return terminalResult(
                    execution,
                    ExecutionStatus.CANCELLED,
                    exitCode,
                    stdout,
                    stderr,
                    ExecutionFailureKind.CANCELLED,
                    "EXECUTION_CANCELLED",
                    null
            );
        }
        if (execution.request instanceof PatchExecutionRequest patch) {
            if (exitCode == 0) {
                return terminalResult(
                        execution,
                        ExecutionStatus.SUCCEEDED,
                        exitCode,
                        stripPatchProtocol(stdout),
                        stderr,
                        null,
                        null,
                        new AppliedPatchDelta(patch.mutations(), true)
                );
            }
            if (exitCode == PATCH_PRECONDITION_EXIT) {
                return terminalResult(
                        execution,
                        ExecutionStatus.FAILED,
                        exitCode,
                        stripPatchProtocol(stdout),
                        stderr,
                        ExecutionFailureKind.INVALID_REQUEST,
                        "PATCH_PRECONDITION_FAILED",
                        null
                );
            }
            List<PatchFileMutation> applied = appliedMutations(patch, stdout.preview());
            AppliedPatchDelta partial = applied.isEmpty() ? null : new AppliedPatchDelta(applied, false);
            return terminalResult(
                    execution,
                    ExecutionStatus.UNKNOWN,
                    exitCode,
                    stripPatchProtocol(stdout),
                    stderr,
                    ExecutionFailureKind.UNKNOWN,
                    exitCode == PATCH_UNKNOWN_EXIT ? "PATCH_OUTCOME_UNKNOWN" : "PATCH_ENTRYPOINT_FAILED",
                    partial
            );
        }
        if (exitCode == 0) {
            return terminalResult(
                    execution,
                    ExecutionStatus.SUCCEEDED,
                    exitCode,
                    stdout,
                    stderr,
                    null,
                    null,
                    null
            );
        }
        return terminalResult(
                execution,
                ExecutionStatus.FAILED,
                exitCode,
                stdout,
                stderr,
                ExecutionFailureKind.PROCESS_EXIT,
                "PROCESS_EXIT_" + exitCode,
                null
        );
    }

    /** 构造统一终态结果。 */
    private static ExecutionResult terminalResult(
            ManagedExecution execution,
            ExecutionStatus status,
            Integer exitCode,
            CollectedOutput stdout,
            CollectedOutput stderr,
            ExecutionFailureKind failureKind,
            String failureCode,
            AppliedPatchDelta delta
    ) {
        Instant started = execution.startedAt == null ? execution.acceptedAt : execution.startedAt;
        return new ExecutionResult(
                execution.request.identity().executionId(),
                status,
                exitCode,
                stdout.preview(),
                stderr.preview(),
                stdout.truncated(),
                stderr.truncated(),
                failureKind,
                failureCode,
                delta,
                started,
                Instant.now()
        );
    }

    /** 持久化内存终态并完成等待通道。 */
    private void complete(
            ManagedExecution execution,
            ExecutionResult result,
            AgentLogContext context
    ) {
        execution.completedAt = result.completedAt();
        execution.status.set(result.status());
        execution.result.complete(result);
        logger.info(
                "infinity.agent.sandbox.completed",
                context,
                "executionId=" + result.executionId() + " status=" + result.status()
        );
        retainTerminal(execution);
    }

    /**
     * 把终态放入按完成顺序计数的明确查询窗口，并回收超过上限的完整请求和输出。
     *
     * <p>这里不能使用无界 Map 或仅靠无人驱动的 TTL。计数窗口使内存上限与吞吐无关；移除时使用
     * execution 实例做条件删除，避免旧终态误删同 ID 的新登记。跨窗口、跨 Worker 重启幂等仍需
     * 外部持久化 ledger，本实现不会冒充该能力。</p>
     */
    private void retainTerminal(ManagedExecution execution) {
        if (!execution.terminalRegistered.compareAndSet(false, true)) {
            return;
        }
        terminalOrder.addLast(new TerminalReference(
                execution.request.identity().executionId(),
                execution
        ));
        retainedTerminalCount.incrementAndGet();
        synchronized (retentionMonitor) {
            while (retainedTerminalCount.get() > config.maximumRetainedTerminalExecutions()) {
                TerminalReference expired = terminalOrder.pollFirst();
                if (expired != null) {
                    executions.remove(expired.executionId(), expired.execution());
                    retainedTerminalCount.decrementAndGet();
                } else {
                    // 队列与计数只在本方法更新；防御性收口避免异常状态下自旋。
                    retainedTerminalCount.set(0);
                }
            }
        }
    }

    /** 解析沙箱入口确认完成的补丁序号。 */
    private static List<PatchFileMutation> appliedMutations(
            PatchExecutionRequest request,
            String output
    ) {
        List<PatchFileMutation> applied = new ArrayList<>();
        for (String line : output.lines().toList()) {
            if (!line.startsWith("INFINITY_APPLIED:")) {
                continue;
            }
            try {
                int index = Integer.parseInt(line.substring("INFINITY_APPLIED:".length()));
                if (index >= 0 && index < request.mutations().size()) {
                    applied.add(request.mutations().get(index));
                }
            } catch (NumberFormatException ignored) {
                // 损坏的协议行不用于证明文件已经提交。
            }
        }
        return List.copyOf(applied);
    }

    /** 从模型可见 stdout 中移除内部补丁确认协议行。 */
    private static CollectedOutput stripPatchProtocol(CollectedOutput output) {
        String visible = output.preview().lines()
                .filter(line -> !line.startsWith("INFINITY_APPLIED:"))
                .reduce((left, right) -> left + "\n" + right)
                .orElse("");
        return new CollectedOutput(visible, output.truncated(), output.totalBytes());
    }

    /** 使用有界收集器排空进程流。 */
    private static CollectedOutput collect(java.io.InputStream input, long maximumBytes) {
        try {
            return new BoundedOutputCollector(maximumBytes).collect(input);
        } catch (IOException failure) {
            throw new IllegalStateException("读取 Docker 输出失败", failure);
        }
    }

    /** 等待 stdin 写入在整次执行截止时间前确定完成。 */
    private static boolean awaitInput(CompletableFuture<Void> input, long deadlineNanos) {
        try {
            if (input.isDone()) {
                input.join();
                return true;
            }
            input.get(remainingMillis(deadlineNanos), TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException | RuntimeException failure) {
            input.cancel(true);
            return false;
        }
    }

    /** 在整次请求截止时间内收口 stdout/stderr；任一缺失都会使协议结果不确定。 */
    private static CollectedOutputs collectBeforeDeadline(
            CompletableFuture<CollectedOutput> stdout,
            CompletableFuture<CollectedOutput> stderr,
            long deadlineNanos
    ) {
        CollectedOutput stdoutValue = awaitOutput(stdout, remainingMillis(deadlineNanos));
        CollectedOutput stderrValue = awaitOutput(stderr, remainingMillis(deadlineNanos));
        return CollectedOutputs.of(stdoutValue, stderrValue);
    }

    /** 容器停止后只在部署方给定的清理窗口内继续排空输出，禁止无限 join。 */
    private CollectedOutputs collectAfterStop(
            CompletableFuture<CollectedOutput> stdout,
            CompletableFuture<CollectedOutput> stderr
    ) {
        long cleanupDeadline = deadlineAfter(config.ioDrainTimeout());
        CollectedOutput stdoutValue = awaitOutput(stdout, remainingMillis(cleanupDeadline));
        CollectedOutput stderrValue = awaitOutput(stderr, remainingMillis(cleanupDeadline));
        return CollectedOutputs.of(stdoutValue, stderrValue);
    }

    /** 有界等待单个输出收集器；失败时取消并返回缺失标记。 */
    private static CollectedOutput awaitOutput(
            CompletableFuture<CollectedOutput> output,
            long timeoutMillis
    ) {
        try {
            if (output.isDone()) {
                return output.join();
            }
            return output.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            output.cancel(true);
            return null;
        } catch (ExecutionException | TimeoutException | RuntimeException failure) {
            output.cancel(true);
            return null;
        }
    }

    /** 在固定清理窗口内等待无返回值的排空任务。 */
    private static boolean awaitVoid(CompletableFuture<Void> future, Duration timeout) {
        try {
            future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return false;
        } catch (ExecutionException | TimeoutException | RuntimeException failure) {
            future.cancel(true);
            return false;
        }
    }

    /** 使用饱和加法计算单调时钟截止时间。 */
    private static long deadlineAfter(Duration duration) {
        long now = System.nanoTime();
        long budget = duration.toNanos();
        return budget > Long.MAX_VALUE - now ? Long.MAX_VALUE : now + budget;
    }

    /** 返回至少一毫秒的剩余等待值；调用方仍会在下一检查点识别截止时间耗尽。 */
    private static long remainingMillis(long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0L) {
            return 1L;
        }
        long millis = TimeUnit.NANOSECONDS.toMillis(remaining);
        return Math.max(1L, millis);
    }

    /** 在跨过 Docker 启动边界前拒绝已经耗尽总预算的请求。 */
    private static void ensureBeforeDeadline(long deadlineNanos) {
        if (System.nanoTime() >= deadlineNanos) {
            throw failure(
                    ExecutionFailureKind.TIMEOUT,
                    "EXECUTION_DEADLINE_EXCEEDED_BEFORE_START",
                    "执行总截止时间在 Docker 启动前已经耗尽"
            );
        }
    }

    /** 把已经通过大小校验的 stdin 写入 Docker CLI 并关闭管道。 */
    private static void writeInput(Process process, byte[] input) {
        try (OutputStream output = process.getOutputStream()) {
            output.write(input);
        } catch (IOException failure) {
            throw new IllegalStateException("写入 Docker 标准输入失败", failure);
        }
    }

    /** 查询并校验 Worker 登记的真实工作区根目录。 */
    private Path trustedWorkspaceRoot(String workspaceId) {
        Path root = workspaceResolver.resolveRoot(workspaceId);
        if (root == null || !Files.isDirectory(root)) {
            throw failure(
                    ExecutionFailureKind.UNKNOWN_WORKSPACE,
                    "UNKNOWN_WORKSPACE",
                    "Worker 未登记逻辑工作区"
            );
        }
        try {
            return root.toRealPath();
        } catch (IOException failure) {
            throw failure(
                    ExecutionFailureKind.UNKNOWN_WORKSPACE,
                    "WORKSPACE_UNAVAILABLE",
                    "Worker 工作区不可用",
                    failure
            );
        }
    }

    /** 要求 executionId 已登记。 */
    private ManagedExecution requireExecution(String executionId) {
        ManagedExecution execution = executions.get(executionId);
        if (execution == null) {
            throw failure(
                    ExecutionFailureKind.INVALID_REQUEST,
                    "EXECUTION_NOT_FOUND",
                    "Worker 中不存在指定执行"
            );
        }
        return execution;
    }

    /** 使用固定命令强制回收容器，失败时由主执行路径收口 UNKNOWN。 */
    private boolean terminateContainerQuietly(ManagedExecution execution) {
        try {
            Process cleanup = new ProcessBuilder(
                    config.dockerBinary(),
                    "rm",
                    "--force",
                    execution.containerName
            ).redirectErrorStream(true).start();
            CompletableFuture<Void> drain = CompletableFuture.runAsync(() -> drainQuietly(cleanup), executor);
            boolean exited = cleanup.waitFor(config.controlTimeout().toMillis(), TimeUnit.MILLISECONDS);
            if (!exited) {
                cleanup.destroyForcibly();
                drain.cancel(true);
                return false;
            }
            return cleanup.exitValue() == 0 && awaitVoid(drain, config.ioDrainTimeout());
        } catch (IOException | InterruptedException ignored) {
            if (ignored instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }

    /** 排空无需保留的控制命令输出。 */
    private static void drainQuietly(Process process) {
        try (var input = process.getInputStream()) {
            input.transferTo(OutputStream.nullOutputStream());
        } catch (IOException ignored) {
            // 控制命令退出码和主执行状态决定最终语义，清理输出失败不覆盖它们。
        }
    }

    /** 关闭父进程持有的管道，解除已经被取消但仍阻塞在 I/O 的收集任务。 */
    private static void closeProcessStreams(Process process) {
        try {
            process.getOutputStream().close();
        } catch (IOException ignored) {
            // 关闭只用于释放资源，不能覆盖已经判定为 UNKNOWN 的执行事实。
        }
        try {
            process.getInputStream().close();
        } catch (IOException ignored) {
            // stdout 关闭失败只表示资源清理不完整，执行结果已经保守收口为 UNKNOWN。
        }
        try {
            process.getErrorStream().close();
        } catch (IOException ignored) {
            // stderr 关闭失败不得把未知结果误报为确定失败或成功。
        }
    }

    /** 创建空输出。 */
    private static CollectedOutput emptyOutput() {
        return new CollectedOutput("", false, 0);
    }

    /** 删除尚未交给容器的临时文件。 */
    private static void deleteTemporaryQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时载荷不得进入日志，后续由 Worker 临时目录生命周期回收。
        }
    }

    /** 生成只包含安全字符的 Docker 容器名称。 */
    private static String containerName(String executionId) {
        String normalized = executionId.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9_.-]", "-");
        return "infinity-" + (normalized.length() > 48 ? normalized.substring(0, 48) : normalized);
    }

    /** 生成容器内工作目录。 */
    private static String containerWorkingDirectory(String relative) {
        return ".".equals(relative) ? "/workspace" : "/workspace/" + relative.replace('\\', '/');
    }

    /** 计算请求幂等指纹；正文参与哈希但绝不进入日志。 */
    private static String requestFingerprint(ExecutionRequest request) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            update(digest, request.kind().name());
            update(digest, request.identity().executionId());
            update(digest, request.workspaceId());
            update(digest, request.workingDirectory());
            update(digest, request.sandboxProfile().fingerprint());
            if (request instanceof ProcessExecutionRequest process) {
                update(digest, process.program());
                process.arguments().forEach(value -> update(digest, value));
                process.environment().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                    update(digest, entry.getKey());
                    update(digest, entry.getValue());
                });
                digest.update(process.standardInput());
            } else if (request instanceof PatchExecutionRequest patch) {
                update(digest, patch.sourcePatchSha256());
                for (PatchFileMutation mutation : patch.mutations()) {
                    update(digest, mutation.kind().name());
                    update(digest, mutation.path());
                    update(digest, String.valueOf(mutation.destinationPath()));
                    update(digest, String.valueOf(mutation.expectedOriginalSha256()));
                    update(digest, mutation.originalContent());
                    update(digest, mutation.replacementContent());
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK 缺少 SHA-256", impossible);
        }
    }

    /** 更新带分隔符的请求指纹。 */
    private static void update(MessageDigest digest, String value) {
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }

    /** 构造 Agent 日志关联上下文。 */
    private static AgentLogContext logContext(ExecutionRequest request) {
        var identity = request.identity();
        return AgentLogContext.task(identity.threadId(), identity.turnId(), identity.taskId())
                .withStep(identity.stepId())
                .withToolCall(identity.toolCallId());
    }

    /** 创建稳定执行网关异常。 */
    private static ExecutionGatewayException failure(
            ExecutionFailureKind kind,
            String code,
            String message
    ) {
        return new ExecutionGatewayException(kind, code, message);
    }

    /** 创建带底层原因的稳定执行网关异常。 */
    private static ExecutionGatewayException failure(
            ExecutionFailureKind kind,
            String code,
            String message,
            Throwable cause
    ) {
        return new ExecutionGatewayException(kind, code, message, cause);
    }

    /** 保存 Docker 命令、标准输入和需要清理的临时文件。 */
    private record DockerInvocation(List<String> command, byte[] standardInput, List<Path> temporaryFiles) {
    }

    /** 保存两个输出流的有界收集结果及是否全部确定。 */
    private record CollectedOutputs(
            CollectedOutput stdout,
            CollectedOutput stderr,
            boolean complete
    ) {
        /** 把缺失输出转换为明确截断的空预览，同时保留 complete=false。 */
        private static CollectedOutputs of(CollectedOutput stdout, CollectedOutput stderr) {
            boolean complete = stdout != null && stderr != null;
            CollectedOutput missing = new CollectedOutput("", true, 0);
            return new CollectedOutputs(
                    stdout == null ? missing : stdout,
                    stderr == null ? missing : stderr,
                    complete
            );
        }
    }

    /** 保存终态查询窗口中的执行 ID 与实例，供条件删除避免 ABA 误删。 */
    private record TerminalReference(String executionId, ManagedExecution execution) {
    }

    /**
     * 在编码阶段限制补丁协议载荷，避免先构造无界 byte[] 再做事后检查。
     */
    private static final class BoundedPayloadOutputStream extends OutputStream {
        private final ByteArrayOutputStream delegate;
        private final long maximumBytes;
        private long writtenBytes;

        /** 创建指定上限的内存载荷流。 */
        private BoundedPayloadOutputStream(long maximumBytes) {
            this.maximumBytes = maximumBytes;
            this.delegate = new ByteArrayOutputStream((int) Math.min(maximumBytes, 8192L));
        }

        /** 写入单字节前检查总输入预算。 */
        @Override
        public void write(int value) throws IOException {
            reserve(1);
            delegate.write(value);
        }

        /** 写入字节段前检查总输入预算。 */
        @Override
        public void write(byte[] values, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, values.length);
            reserve(length);
            delegate.write(values, offset, length);
        }

        /** 返回已通过限制的协议载荷副本。 */
        private byte[] toByteArray() {
            return delegate.toByteArray();
        }

        /** 使用减法比较避免累计长度溢出。 */
        private void reserve(int additionalBytes) throws PayloadLimitException {
            if (additionalBytes > maximumBytes - writtenBytes) {
                throw new PayloadLimitException();
            }
            writtenBytes += additionalBytes;
        }
    }

    /** 标识补丁编码在内存分配前已经超过可信输入预算。 */
    private static final class PayloadLimitException extends IOException {
        /** 创建不携带补丁正文的稳定内部异常。 */
        private PayloadLimitException() {
            super("补丁协议载荷超过输入预算");
        }
    }

    /** 保存一次执行的内存状态；持久化由 Worker 上层仓储适配负责。 */
    private static final class ManagedExecution {
        private final ExecutionRequest request;
        private final String requestFingerprint;
        private final Instant acceptedAt;
        private final String containerName;
        private final AtomicReference<ExecutionStatus> status;
        private final AtomicReference<ExecutionControl> requestedControl;
        private final CompletableFuture<ExecutionResult> result;
        private final AtomicBoolean terminalRegistered;
        private volatile Instant startedAt;
        private volatile Instant completedAt;
        private volatile Process dockerProcess;
        private volatile java.util.concurrent.Future<?> future;

        /** 创建处于 ACCEPTED 状态的执行记录。 */
        private ManagedExecution(ExecutionRequest request, String requestFingerprint) {
            this.request = request;
            this.requestFingerprint = requestFingerprint;
            this.acceptedAt = Instant.now();
            this.containerName = containerName(request.identity().executionId());
            this.status = new AtomicReference<>(ExecutionStatus.ACCEPTED);
            this.requestedControl = new AtomicReference<>();
            this.result = new CompletableFuture<>();
            this.terminalRegistered = new AtomicBoolean();
        }
    }
}
