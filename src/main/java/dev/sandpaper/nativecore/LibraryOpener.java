package dev.sandpaper.nativecore;

import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.nio.file.Path;

@FunctionalInterface
public interface LibraryOpener {
    SymbolLookup open(Path path, Arena arena);

    static LibraryOpener platform() {
        return SymbolLookup::libraryLookup;
    }
}
