package dev.infinityagent.appserver.protocol;

/**
 * 描述最近 Thread 列表的有界查询。
 *
 * @param limit 最大返回数量
 */
public record ThreadListParams(int limit) {
    /** 限制单次列表规模，避免客户端请求导致大对象驻留。 */
    public ThreadListParams {
        if (limit < 1 || limit > 200) {
            throw new IllegalArgumentException("limit 必须位于 1 到 200");
        }
    }
}
