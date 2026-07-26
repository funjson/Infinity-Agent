package dev.infinityagent.worker.api;

/**
 * 返回不包含模型正文、Secret 或第三方异常正文的 Worker 错误。
 */
public record WorkerErrorResponse(String code, String message) {
}
