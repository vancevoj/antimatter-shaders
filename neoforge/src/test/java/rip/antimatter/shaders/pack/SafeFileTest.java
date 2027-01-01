package rip.antimatter.shaders.pack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SafeFileTest {
    @TempDir
    Path tmp;

    @Test
    void theOldSettingsStayWhenTheNewOnesCannotBeWritten() throws Exception {
        Path f = tmp.resolve("antimatter_shaders.properties");
        SafeFile.write(f, "first\n");
        SafeFile.write(f, "second\n");
        assertEquals("second\n", Files.readString(f));
        Files.createDirectory(tmp.resolve("antimatter_shaders.properties." + ProcessHandle.current().pid() + ".new")); // stands for a full disk: nothing new can be written
        assertThrows(IOException.class, () -> SafeFile.write(f, "third\n"));
        assertEquals("second\n", Files.readString(f));
        try (var all = Files.list(tmp)) {
            assertEquals(1, all.count(), "nothing is left lying beside it");
        }
    }

    @Test
    void aLinkedFileStaysALink() throws Exception {
        Path real = Files.writeString(tmp.resolve("elsewhere"), "old"), link = tmp.resolve("pack.zip.txt");
        try {
            Files.createSymbolicLink(link, real);
        } catch (IOException | UnsupportedOperationException e) {
            return; // no links here (Windows without the right)
        }
        SafeFile.write(link, "new");
        assertEquals("new", Files.readString(real));
        assertEquals(true, Files.isSymbolicLink(link));
    }
}
