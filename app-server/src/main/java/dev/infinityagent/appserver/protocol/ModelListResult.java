package dev.infinityagent.appserver.protocol;

import java.util.List;
import java.util.Objects;

/**
 * 返回已启用模型目录的一页结果。
 *
 * <p>C3 的目录由本地静态配置装配，不需要分页，因此 {@code nextCursor} 固定为空；
 * 保留字段以对齐 Codex App Server 的列表结果形状。</p>
 *
 * @param data 稳定排序的模型目录
 * @param nextCursor 下一页游标，当前固定为空
 */
public record ModelListResult(List<ModelView> data, String nextCursor) {
    /** 复制目录，防止协议响应在写线程排队期间被调用方修改。 */
    public ModelListResult {
        data = List.copyOf(Objects.requireNonNull(data, "data 不能为空"));
    }
}
