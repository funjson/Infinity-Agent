package dev.infinityagent.tools.execution.diff;

import dev.infinityagent.execution.model.ExecutionIdentity;
import dev.infinityagent.execution.patch.AppliedPatchDelta;
import dev.infinityagent.execution.patch.PatchChangeKind;
import dev.infinityagent.execution.patch.PatchFileMutation;
import dev.infinityagent.logging.AgentLogContext;
import dev.infinityagent.logging.InfinityLogger;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 按 Task/Turn 聚合 Worker 已确认提交的精确补丁变化。
 *
 * <p>该类型对应 Codex {@code TurnDiffTracker} 的核心职责：只消费已经提交的
 * {@link AppliedPatchDelta}，在内存中保存本轮首次看到的基线内容和最新内容，不重新读取工作区。
 * 这样即使工作区随后发生并发变化，已生成的差异也不会把其他任务的内容错误归入当前 Turn。</p>
 *
 * <p>Codex 在收到非精确 Delta 时会立即使整个 Tracker 失效并清除旧差异。本实现保持相同不变量；
 * 对无法返回逐文件变化的 {@code exec_process}，由工具在派发边界后显式调用 {@link #invalidate}。
 * 使用完整文件内容生成粗粒度 Unified Diff 是 Infinity 的 Java 适配，对应 Codex 在差异算法超时后的
 * content-exact fallback，避免复杂差异计算长期占用 CPU。</p>
 */
public final class TurnDiffTracker {
    private static final String ZERO_OID = "0000000000000000000000000000000000000000";
    private static final String REGULAR_FILE_MODE = "100644";

    private final ConcurrentMap<TurnDiffKey, MutableTurnDiff> turns;
    private final InfinityLogger logger;

    /**
     * 创建进程内 Turn 差异追踪器。
     *
     * <p>该对象必须由组合根创建为共享实例，同时注入 {@code apply_patch}、{@code exec_process}
     * 和最终差异查询入口；不能为每个工具分别创建实例。</p>
     */
    public TurnDiffTracker() {
        this.turns = new ConcurrentHashMap<>();
        this.logger = InfinityLogger.getLogger(TurnDiffTracker.class);
    }

    /**
     * 吸收一次 Worker 已确认的补丁变化并重新计算本轮净差异。
     *
     * <p>同一个 Task/Turn 的更新在单个可变状态上串行化。不同 Turn 可以并发更新，
     * 不需要用全局锁阻塞彼此。</p>
     *
     * @param identity 补丁执行身份
     * @param delta Worker 确认的文件变化
     */
    public void track(ExecutionIdentity identity, AppliedPatchDelta delta) {
        Objects.requireNonNull(identity, "identity 不能为空");
        Objects.requireNonNull(delta, "delta 不能为空");
        TurnDiffKey key = new TurnDiffKey(identity.taskId(), identity.turnId());
        MutableTurnDiff turn = turns.computeIfAbsent(key, ignored -> new MutableTurnDiff());
        boolean updated = turn.track(delta);
        if (!updated) {
            if (!delta.exact()) {
                logInvalidation(identity, TurnDiffInvalidationReason.INEXACT_PATCH_DELTA);
            }
            return;
        }
        logger.info(
                "infinity.agent.turn_diff.updated",
                logContext(identity),
                "changeCount=" + delta.changes().size()
        );
    }

    /**
     * 使当前 Task/Turn 的差异永久失效，并删除此前聚合的文件内容和差异文本。
     *
     * <p>失效是单向状态转换。后续即使再次收到精确补丁，也不能证明失效期间没有遗漏写入，
     * 因此不会恢复为精确状态。</p>
     *
     * @param identity 触发失效的执行身份
     * @param reason 确定失效原因
     */
    public void invalidate(ExecutionIdentity identity, TurnDiffInvalidationReason reason) {
        Objects.requireNonNull(identity, "identity 不能为空");
        Objects.requireNonNull(reason, "reason 不能为空");
        TurnDiffKey key = new TurnDiffKey(identity.taskId(), identity.turnId());
        MutableTurnDiff turn = turns.computeIfAbsent(key, ignored -> new MutableTurnDiff());
        if (turn.invalidate(reason)) {
            logInvalidation(identity, reason);
        }
    }

    /**
     * 查询当前 Task/Turn 的最新差异快照。
     *
     * @param taskId Task 标识
     * @param turnId Turn 标识
     * @return 不暴露内部可变集合的不可变快照
     */
    public TurnDiffSnapshot query(UUID taskId, UUID turnId) {
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        MutableTurnDiff turn = turns.get(new TurnDiffKey(taskId, turnId));
        if (turn == null) {
            return new TurnDiffSnapshot(taskId, turnId, TurnDiffState.EMPTY, "", 0, null);
        }
        return turn.snapshot(taskId, turnId);
    }

    /**
     * 在最终结果已经持久化或发送后释放本轮保存的文件正文。
     *
     * <p>当前阶段只提供进程内实时聚合，不把源码正文写入数据库。生命周期拥有者必须在
     * Task 终结后调用本方法，避免长时间运行的服务保留已经完成的源码内容。</p>
     *
     * @param taskId Task 标识
     * @param turnId Turn 标识
     */
    public void evict(UUID taskId, UUID turnId) {
        Objects.requireNonNull(taskId, "taskId 不能为空");
        Objects.requireNonNull(turnId, "turnId 不能为空");
        turns.remove(new TurnDiffKey(taskId, turnId));
    }

    /**
     * 写入不包含源码或差异正文的失效事件。
     */
    private void logInvalidation(ExecutionIdentity identity, TurnDiffInvalidationReason reason) {
        logger.warn(
                "infinity.agent.turn_diff.invalidated",
                logContext(identity),
                "reason=" + reason.name()
        );
    }

    /**
     * 创建能够关联 Thread、Turn、Task、Step 和 Tool Call 的安全日志上下文。
     */
    private static AgentLogContext logContext(ExecutionIdentity identity) {
        return AgentLogContext.task(identity.threadId(), identity.turnId(), identity.taskId())
                .withStep(identity.stepId())
                .withToolCall(identity.toolCallId());
    }

    /**
     * 计算 Git Blob 对象标识，使展示差异保持常见 Git Unified Diff 结构。
     */
    private static String gitBlobOid(String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        byte[] header = ("blob " + bytes.length + "\0").getBytes(StandardCharsets.UTF_8);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            digest.update(header);
            digest.update(bytes);
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("当前 JDK 不支持 Git Blob 所需的 SHA-1", impossible);
        }
    }

    /**
     * Task 与 Turn 的复合键，避免不同 Task 重用同一 Turn 标识时互相污染。
     */
    private record TurnDiffKey(UUID taskId, UUID turnId) {
        /**
         * 校验复合键组成部分。
         */
        private TurnDiffKey {
            Objects.requireNonNull(taskId, "taskId 不能为空");
            Objects.requireNonNull(turnId, "turnId 不能为空");
        }
    }

    /**
     * 保存单个 Task/Turn 的首次内容、最新内容和移动来源关系。
     *
     * <p>所有方法由实例锁保护；锁粒度只覆盖当前 Turn。</p>
     */
    private static final class MutableTurnDiff {
        private final Map<String, String> baselineByPath = new HashMap<>();
        private final Map<String, String> currentByPath = new HashMap<>();
        private final Map<String, String> originByCurrentPath = new HashMap<>();
        private String unifiedDiff = "";
        private int appliedDeltaCount;
        private TurnDiffInvalidationReason invalidationReason;

        /**
         * 应用精确变化；失效状态和非精确变化都不会继续更新文件内容。
         */
        private synchronized boolean track(AppliedPatchDelta delta) {
            if (invalidationReason != null) {
                return false;
            }
            if (!delta.exact()) {
                invalidate(TurnDiffInvalidationReason.INEXACT_PATCH_DELTA);
                return false;
            }
            for (PatchFileMutation mutation : delta.changes()) {
                apply(mutation);
            }
            appliedDeltaCount++;
            unifiedDiff = renderUnifiedDiff();
            return true;
        }

        /**
         * 执行单向失效转换并及时释放源码正文。
         */
        private synchronized boolean invalidate(TurnDiffInvalidationReason reason) {
            if (invalidationReason != null) {
                return false;
            }
            invalidationReason = reason;
            baselineByPath.clear();
            currentByPath.clear();
            originByCurrentPath.clear();
            unifiedDiff = "";
            return true;
        }

        /**
         * 创建当前稳定快照。
         */
        private synchronized TurnDiffSnapshot snapshot(UUID taskId, UUID turnId) {
            if (invalidationReason != null) {
                return new TurnDiffSnapshot(
                        taskId,
                        turnId,
                        TurnDiffState.INVALIDATED,
                        "",
                        appliedDeltaCount,
                        invalidationReason
                );
            }
            TurnDiffState state = unifiedDiff.isEmpty() ? TurnDiffState.EMPTY : TurnDiffState.EXACT;
            return new TurnDiffSnapshot(taskId, turnId, state, unifiedDiff, appliedDeltaCount, null);
        }

        /**
         * 按 Codex TurnDiffTracker 的 Add、Update、Delete 与 Move 合并规则更新内存状态。
         */
        private void apply(PatchFileMutation mutation) {
            switch (mutation.kind()) {
                case ADD -> applyAdd(mutation);
                case UPDATE -> applyUpdate(mutation);
                case DELETE -> applyDelete(mutation);
                case MOVE -> applyMove(mutation);
            }
        }

        /**
         * 应用新增；同一 Turn 中先删除再新增同一路径会自然表现为 Update。
         */
        private void applyAdd(PatchFileMutation mutation) {
            originByCurrentPath.remove(mutation.path());
            currentByPath.put(mutation.path(), mutation.replacementContent());
        }

        /**
         * 保存首次看到的旧内容，并用最新内容覆盖当前值。
         */
        private void applyUpdate(PatchFileMutation mutation) {
            String path = mutation.path();
            if (!currentByPath.containsKey(path) && !baselineByPath.containsKey(path)) {
                baselineByPath.put(path, mutation.originalContent());
            }
            currentByPath.put(path, mutation.replacementContent());
        }

        /**
         * 应用删除；若文件是本轮新增或移动后的当前值，则不错误创建新的基线。
         */
        private void applyDelete(PatchFileMutation mutation) {
            String path = mutation.path();
            if (currentByPath.remove(path) == null && !baselineByPath.containsKey(path)) {
                baselineByPath.put(path, mutation.originalContent());
            }
            originByCurrentPath.remove(path);
        }

        /**
         * 应用移动并保留最初来源，使连续移动最终只展示一个来源到最终目标的变化。
         */
        private void applyMove(PatchFileMutation mutation) {
            String source = mutation.path();
            String destination = Objects.requireNonNull(mutation.destinationPath(), "移动目标不能为空");
            if (!currentByPath.containsKey(source) && !baselineByPath.containsKey(source)) {
                baselineByPath.put(source, mutation.originalContent());
            }
            String origin = originByCurrentPath.remove(source);
            if (origin == null) {
                origin = source;
            }
            currentByPath.remove(source);
            currentByPath.put(destination, mutation.replacementContent());
            originByCurrentPath.remove(destination);
            if (!destination.equals(origin)) {
                originByCurrentPath.put(destination, origin);
            }
        }

        /**
         * 重新生成本轮净变化；输出按路径排序，保证相同输入产生稳定结果。
         */
        private String renderUnifiedDiff() {
            Map<String, String> renamePairs = renamePairs();
            Set<String> destinations = new HashSet<>(renamePairs.values());
            Set<String> handled = new HashSet<>();
            Set<String> paths = new TreeSet<>(Comparator.naturalOrder());
            paths.addAll(baselineByPath.keySet());
            paths.addAll(currentByPath.keySet());
            StringBuilder aggregated = new StringBuilder();
            for (String path : paths) {
                if (!handled.add(path) || destinations.contains(path)) {
                    continue;
                }
                String destination = renamePairs.get(path);
                String rightPath = destination == null ? path : destination;
                if (destination != null) {
                    handled.add(destination);
                }
                appendFileDiff(
                        aggregated,
                        path,
                        baselineByPath.get(path),
                        rightPath,
                        currentByPath.get(rightPath)
                );
            }
            return aggregated.toString();
        }

        /**
         * 只保留能够被基线和当前状态共同证明的移动配对。
         */
        private Map<String, String> renamePairs() {
            Map<String, String> pairs = new HashMap<>();
            for (Map.Entry<String, String> entry : originByCurrentPath.entrySet()) {
                String destination = entry.getKey();
                String origin = entry.getValue();
                if (!destination.equals(origin)
                        && !currentByPath.containsKey(origin)
                        && currentByPath.containsKey(destination)
                        && baselineByPath.containsKey(origin)
                        && !baselineByPath.containsKey(destination)) {
                    pairs.put(origin, destination);
                }
            }
            return pairs;
        }

        /**
         * 追加一个 Git 风格的内容精确粗粒度差异。
         */
        private static void appendFileDiff(
                StringBuilder target,
                String leftPath,
                String leftContent,
                String rightPath,
                String rightContent
        ) {
            if (Objects.equals(leftContent, rightContent)) {
                return;
            }
            target.append("diff --git ")
                    .append(displayPath("a/", leftPath))
                    .append(' ')
                    .append(displayPath("b/", rightPath))
                    .append('\n');
            if (leftContent == null) {
                target.append("new file mode ").append(REGULAR_FILE_MODE).append('\n');
            } else if (rightContent == null) {
                target.append("deleted file mode ").append(REGULAR_FILE_MODE).append('\n');
            }
            target.append("index ")
                    .append(leftContent == null ? ZERO_OID : gitBlobOid(leftContent))
                    .append("..")
                    .append(rightContent == null ? ZERO_OID : gitBlobOid(rightContent))
                    .append('\n');
            target.append("--- ")
                    .append(leftContent == null ? "/dev/null" : displayPath("a/", leftPath))
                    .append('\n');
            target.append("+++ ")
                    .append(rightContent == null ? "/dev/null" : displayPath("b/", rightPath))
                    .append('\n');
            appendWholeFileHunk(target, leftContent, rightContent);
        }

        /**
         * 输出完整文件 Hunk；该回退虽然不追求最短差异，但内容和行尾语义保持精确。
         */
        private static void appendWholeFileHunk(StringBuilder target, String leftContent, String rightContent) {
            List<String> leftLines = lines(leftContent);
            List<String> rightLines = lines(rightContent);
            target.append("@@ -")
                    .append(leftLines.isEmpty() ? "0,0" : "1," + leftLines.size())
                    .append(" +")
                    .append(rightLines.isEmpty() ? "0,0" : "1," + rightLines.size())
                    .append(" @@\n");
            appendLines(target, '-', leftLines, leftContent);
            appendLines(target, '+', rightLines, rightContent);
        }

        /**
         * 把文本拆分为差异行，并避免把结尾换行错误解释成额外空行。
         */
        private static List<String> lines(String content) {
            if (content == null || content.isEmpty()) {
                return List.of();
            }
            String[] split = content.split("\\R", -1);
            int size = split.length;
            if (endsWithLineBreak(content)) {
                size--;
            }
            List<String> lines = new ArrayList<>(size);
            for (int index = 0; index < size; index++) {
                lines.add(split[index]);
            }
            return lines;
        }

        /**
         * 追加带前缀的内容行，并在需要时标记文件末尾没有换行。
         */
        private static void appendLines(
                StringBuilder target,
                char prefix,
                List<String> lines,
                String originalContent
        ) {
            for (String line : lines) {
                target.append(prefix).append(line).append('\n');
            }
            if (!lines.isEmpty() && !endsWithLineBreak(originalContent)) {
                target.append("\\ No newline at end of file\n");
            }
        }

        /**
         * 判断内容是否以任一种常见 Unicode 行结束符结尾。
         */
        private static boolean endsWithLineBreak(String content) {
            if (content == null || content.isEmpty()) {
                return false;
            }
            char last = content.charAt(content.length() - 1);
            return last == '\n' || last == '\r' || last == '\u0085' || last == '\u2028' || last == '\u2029';
        }

        /**
         * 对包含空白或控制字符的路径加引号，避免展示结果产生歧义。
         */
        private static String displayPath(String prefix, String path) {
            String value = prefix + path;
            if (value.matches("[A-Za-z0-9._/+-]+")) {
                return value;
            }
            return '"' + value
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\t", "\\t")
                    .replace("\r", "\\r")
                    .replace("\n", "\\n") + '"';
        }
    }
}
