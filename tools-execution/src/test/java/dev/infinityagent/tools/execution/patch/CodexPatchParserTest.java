package dev.infinityagent.tools.execution.patch;

import dev.infinityagent.execution.patch.PatchChangeKind;
import dev.infinityagent.workspace.model.WorkspaceDescriptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 验证 Patch Harness 在写入前计算精确变化。 */
class CodexPatchParserTest {
    @TempDir
    Path temporaryDirectory;

    /** 验证更新上下文和新增文件能够形成确定 Mutation。 */
    @Test
    void parsesUpdateAndAddWithoutWritingWorkspace() throws Exception {
        Files.writeString(temporaryDirectory.resolve("old.txt"), "alpha\nbeta\n");
        WorkspaceDescriptor workspace = new WorkspaceDescriptor(
                "test",
                temporaryDirectory,
                temporaryDirectory,
                "."
        );

        ParsedPatch parsed = new CodexPatchParser().parse("""
                *** Begin Patch
                *** Update File: old.txt
                @@
                 alpha
                -beta
                +gamma
                *** Add File: new.txt
                +new
                *** End Patch
                """, workspace);

        assertEquals(2, parsed.mutations().size());
        assertEquals(PatchChangeKind.UPDATE, parsed.mutations().get(0).kind());
        assertEquals("alpha\ngamma\n", parsed.mutations().get(0).replacementContent());
        assertEquals(PatchChangeKind.ADD, parsed.mutations().get(1).kind());
        assertEquals(false, Files.exists(temporaryDirectory.resolve("new.txt")));
    }
}
