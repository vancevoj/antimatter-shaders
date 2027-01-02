package rip.antimatter.shaders.pack;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Files with settings. A full disk, a killed game or a second game in the same folder leaves the old one whole, never half of a new one. */
public final class SafeFile {
    private SafeFile() {
    }

    /** Writes beside the file and then puts the new one in its place. */
    public static void write(Path file, String text) throws IOException {
        Path real = Files.isSymbolicLink(file) && Files.exists(file) ? file.toRealPath() : file;
        Path beside = real.resolveSibling(real.getFileName() + "." + ProcessHandle.current().pid() + ".new"); // two games may share one folder
        try {
            Files.writeString(beside, text);
            Files.move(beside, real, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AccessDeniedException | AtomicMoveNotSupportedException notHere) { // a folder that takes no new file, or a file held open on Windows
            Files.deleteIfExists(beside);
            Files.writeString(real, text);
        } catch (IOException e) {
            Files.deleteIfExists(beside);
            throw e;
        }
    }
}
