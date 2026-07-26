package dev.infinityagent.sandbox.docker.protocol;

import dev.infinityagent.execution.patch.PatchChangeKind;
import dev.infinityagent.execution.patch.PatchFileMutation;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 编解码 Docker stdin 中传输的补丁变化。
 *
 * <p>二进制长度前缀避免文件正文、换行或模型内容被解释成命令参数。协议仅在 Worker
 * 与固定沙箱入口之间使用，不写入日志。</p>
 */
public final class PatchMutationCodec {
    private static final int MAGIC = 0x49415035;
    private static final int MAX_CHANGES = 1_000;
    private static final int MAX_TEXT_BYTES = 16 * 1024 * 1024;

    /** 禁止实例化纯协议工具类。 */
    private PatchMutationCodec() {
    }

    /**
     * 编码变化列表。
     *
     * @param output 输出流
     * @param mutations 确定文件变化
     * @throws IOException 写入失败
     */
    public static void write(OutputStream output, List<PatchFileMutation> mutations) throws IOException {
        DataOutputStream data = new DataOutputStream(output);
        data.writeInt(MAGIC);
        data.writeInt(mutations.size());
        for (PatchFileMutation mutation : mutations) {
            data.writeUTF(mutation.kind().name());
            data.writeUTF(mutation.path());
            writeNullable(data, mutation.destinationPath());
            writeNullable(data, mutation.expectedOriginalSha256());
            writeText(data, mutation.originalContent());
            writeText(data, mutation.replacementContent());
        }
        data.flush();
    }

    /**
     * 解码并限制变化数量与正文大小。
     *
     * @param input 输入流
     * @return 不可变变化列表
     * @throws IOException 协议损坏或输入失败
     */
    public static List<PatchFileMutation> read(InputStream input) throws IOException {
        DataInputStream data = new DataInputStream(input);
        if (data.readInt() != MAGIC) {
            throw new IOException("补丁协议标识不匹配");
        }
        int count = data.readInt();
        if (count < 1 || count > MAX_CHANGES) {
            throw new IOException("补丁变化数量超出范围");
        }
        List<PatchFileMutation> values = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            values.add(new PatchFileMutation(
                    PatchChangeKind.valueOf(data.readUTF()),
                    data.readUTF(),
                    readNullable(data),
                    readNullable(data),
                    readText(data),
                    readText(data)
            ));
        }
        return List.copyOf(values);
    }

    /** 写入可空短文本。 */
    private static void writeNullable(DataOutputStream output, String value) throws IOException {
        output.writeBoolean(value != null);
        if (value != null) {
            output.writeUTF(value);
        }
    }

    /** 读取可空短文本。 */
    private static String readNullable(DataInputStream input) throws IOException {
        return input.readBoolean() ? input.readUTF() : null;
    }

    /** 写入可能较大的 UTF-8 正文。 */
    private static void writeText(DataOutputStream output, String value) throws IOException {
        byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length > MAX_TEXT_BYTES) {
            throw new IOException("补丁正文超过协议预算");
        }
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    /** 读取有界 UTF-8 正文。 */
    private static String readText(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > MAX_TEXT_BYTES) {
            throw new IOException("补丁正文字节数非法");
        }
        byte[] bytes = input.readNBytes(length);
        if (bytes.length != length) {
            throw new IOException("补丁正文提前结束");
        }
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }
}
