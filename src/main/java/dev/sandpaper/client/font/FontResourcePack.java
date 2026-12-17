package dev.sandpaper.client.font;
import com.google.common.collect.ImmutableSet;
import dev.sandpaper.Sandpaper;
import dev.sandpaper.font.FontLibrary;
import dev.sandpaper.font.FontLibrary.Face;
import dev.sandpaper.font.FontSafetyGate;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.AbstractPackMetadataResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackMetadataResources;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.RepositorySource;
import net.minecraft.server.packs.resources.IoSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
public final class FontResourcePack extends AbstractPackMetadataResources implements PackResources {
    public static final String NAMESPACE = Sandpaper.MOD_ID;
    public static final String PACK_ID = "sandpaper_fonts";
    private static final String FONT_DIRECTORY = "font/";
    private static final String FONT_DEFINITION_SUFFIX = ".json";
    // Identifier for Minecraft's default fallback font.
    static final String DEFAULT_NAMESPACE = "minecraft";
    static final String DEFAULT_PATH = "font/default.json";
    static final String FALLBACK_FONT = DEFAULT_NAMESPACE + ":default";
    private static final Logger LOGGER = LoggerFactory.getLogger(Sandpaper.MOD_ID);
    private static String definitionPath(String id) {
        return FONT_DIRECTORY + id + FONT_DEFINITION_SUFFIX;
    }
    private static String definitionId(String path) {
        if (!path.startsWith(FONT_DIRECTORY) || !path.endsWith(FONT_DEFINITION_SUFFIX)) {
            return null;
        }
        return path.substring(FONT_DIRECTORY.length(),
                path.length() - FONT_DEFINITION_SUFFIX.length());
    }
    private static final Set<OpenOption> READ_NO_LINKS = Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    private static final Set<String> OURS = ImmutableSet.of(NAMESPACE);
    private static final Set<String> OURS_AND_VANILLAS =
            ImmutableSet.of(NAMESPACE, DEFAULT_NAMESPACE);
    private static final byte[] PACK_META_BYTES = FontLibrary.packMetaJson(
            SharedConstants.RESOURCE_PACK_FORMAT_MAJOR,
            "Fonts discovered in the Sandpaper fonts folder").getBytes(StandardCharsets.UTF_8);
    private record DefinitionKey(String faceId, float size, float oversample, String fallback) {
    }
    private static final class DefinitionCache {
        private final LinkedHashMap<DefinitionKey, byte[]> entries =
                new LinkedHashMap<>(16, 0.75f, true);
        private synchronized byte[] definition(Face face, Selection selection, String fallback) {
            DefinitionKey key = new DefinitionKey(face.id(), selection.size(),
                    selection.oversample(), fallback);
            byte[] bytes = entries.get(key);
            if (bytes == null) {
                bytes = FontLibrary.definitionJson(NAMESPACE, face, key.size(),
                        key.oversample(), fallback).getBytes(StandardCharsets.UTF_8);
                if (entries.size() == 256) {
                    entries.pollFirstEntry();
                }
                entries.put(key, bytes);
            }
            return bytes;
        }
    }
    // Snapshot of the current font settings.
    public record Selection(String fontId, boolean everything, float size, float oversample) {
        public static Selection of(String fontId, boolean everything,
                float size, float oversample) {
            return new Selection(fontId == null ? "" : fontId, everything, size, oversample);
        }
    }
    private final FontLibrary library;
    private final Supplier<Selection> selection;
    private final DefinitionCache definitions;
    private final Set<String> probed = ConcurrentHashMap.newKeySet();
    FontResourcePack(PackLocationInfo location, FontLibrary library,
                     Supplier<Selection> selection) {
        this(location, library, selection, new DefinitionCache());
    }
    private FontResourcePack(PackLocationInfo location, FontLibrary library,
            Supplier<Selection> selection, DefinitionCache definitions) {
        super(location);
        this.library = library;
        this.selection = selection;
        this.definitions = definitions;
    }
    // Returns the face to override with, or null.
    private Face overriding(Selection current) {
        if (current == null || !current.everything() || current.fontId().isEmpty()) {
            return null;
        }
        return library.face(current.fontId());
    }
    // Returns the definition, logging load problems.
    private byte[] definition(Face face, Selection chosen, String fallback) {
        byte[] json = definitions.definition(face, chosen, fallback);
        announceProblems(face);
        return json;
    }
    // Falls back to vanilla for missing glyphs.
    private byte[] ownFontDefinition(Face face) {
        return definition(face, selection.get(), FALLBACK_FONT);
    }
    private byte[] defaultFontDefinition(Face published, Selection requested) {
        Selection chosen = selection.get();
        Face current = overriding(chosen);
        if (current == null) {
            current = published;
            chosen = requested;
        }
        return definition(current, chosen, null);
    }
    // Logs each face's load failure once.
    private void announceProblems(Face face) {
        if (!probed.add(face.id())) {
            return;
        }
        String named = FontLibrary.ttfFile(NAMESPACE, face);
        Identifier parsed = Identifier.tryParse(named);
        Identifier opened = parsed == null ? null : parsed.withPrefix("font/");
        if (opened == null || getResource(PackType.CLIENT_RESOURCES, opened) == null) {
            String cause;
            if (opened == null) {
                cause = "its file name is unparsable";
            } else {
                String published = FontLibrary.ttfId(opened.getPath());
                Face listed = library.face(published);
                if (listed == null) {
                    cause = "no longer lists a face named \"" + published
                            + "\"";
                } else if (!library.contains(listed.file())) {
                    cause = "\"" + listed.file() + "\" is no longer a file inside the "
                            + "fonts folder";
                } else {
                    cause = "nothing answered for \"" + opened.getPath()
                            + "\"";
                }
            }
            LOGGER.error("Sandpaper font \"{}\" ({}) is ignored and the game keeps "
                    + "vanilla lettering: definition \"{}\" "
                    + "unusable: {}.",
                    face.displayName(), face.file(), named, cause);
            return;
        }
        if (!FontLibrary.looksLikeTrueType(face.file())) {
            LOGGER.warn("Sandpaper font \"{}\" ({}) does not start with a TrueType "
                    + "signature. Ignored, vanilla lettering used. Choose a .ttf "
                    + "file.",
                    face.displayName(), face.file());
        }
    }
    public static PackLocationInfo locationInfo() {
        return new PackLocationInfo(
                PACK_ID,
                Component.literal("Sandpaper fonts"),
                PackSource.BUILT_IN,
                Optional.empty());
    }
    public static RepositorySource source(FontLibrary library, Supplier<Selection> selection) {
        DefinitionCache definitions = new DefinitionCache();
        return consumer -> {
            PackLocationInfo location = locationInfo();
            Pack pack = Pack.readMetaAndCreate(
                    location,
                    new Pack.ResourcesSupplier() {
                        @Override
                        public PackMetadataResources openMetadata(PackLocationInfo info) {
                            return new FontResourcePack(info, library, selection, definitions);
                        }
                        @Override
                        public Stream<PackResources> openResources(PackLocationInfo info,
                                Pack.Metadata meta) {
                            return Stream.of(new FontResourcePack(info, library, selection, definitions));
                        }
                    },
                    PackType.CLIENT_RESOURCES,
                    new PackSelectionConfig(true, Pack.Position.TOP, false));
            if (pack != null) {
                consumer.accept(pack);
            }
        };
    }
    @Override
    public IoSupplier<InputStream> getRootResource(String... path) {
        if (path.length == 1 && PACK_META.equals(path[0])) {
            return () -> stream(PACK_META_BYTES);
        }
        return null;
    }
    @Override
    public IoSupplier<InputStream> getResource(PackType type, Identifier id) {
        if (type != PackType.CLIENT_RESOURCES) {
            return null;
        }
        if (DEFAULT_NAMESPACE.equals(id.getNamespace())) {
            if (!DEFAULT_PATH.equals(id.getPath())) {
                return null;
            }
            Selection requested = selection.get();
            Face face = overriding(requested);
            return face == null ? null
                    : () -> stream(defaultFontDefinition(face, requested));
        }
        if (!NAMESPACE.equals(id.getNamespace())) {
            return null;
        }
        String path = id.getPath();
        String name = definitionId(path);
        if (name != null) {
            Face face = library.face(name);
            return face == null ? null : () -> stream(ownFontDefinition(face));
        }
        String ttfId = FontLibrary.ttfId(path);
        if (ttfId != null) {
            Face face = library.face(ttfId);
            if (face == null || !library.contains(face.file())) {
                return null;
            }
            return () -> new VerifiedFaceStream(servedFace(face.file()));
        }
        return null;
    }
    public static ByteBuffer admitStream(InputStream in) throws IOException {
        if (in instanceof VerifiedFaceStream verified) {
            byte[] admitted = verified.takeUntouched();
            if (admitted != null) {
                return copyToNative(admitted, FontGuard::lwjgl);
            }
        }
        return FontGuard.admit(in);
    }
    static ByteBuffer admitStream(InputStream in, Supplier<FontGuard.Memory> memories,
            Supplier<byte[]> safes) throws IOException {
        if (in instanceof VerifiedFaceStream verified) {
            byte[] admitted = verified.takeUntouched();
            if (admitted != null) {
                return copyToNative(admitted, memories);
            }
        }
        return FontGuard.admit(in, FontSafetyGate.maxFileBytes(), memories, safes);
    }
    private static ByteBuffer copyToNative(byte[] admitted, Supplier<FontGuard.Memory> memories) {
        FontGuard.Memory memory = memories.get();
        ByteBuffer buffer = memory.alloc(admitted.length);
        if (buffer == null) {
            throw new IllegalStateException("could not allocate " + admitted.length + " bytes");
        }
        try {
            buffer.put(admitted).flip();
            return buffer;
        } catch (RuntimeException | Error failed) {
            try {
                buffer.clear();
                memory.free(buffer);
            } catch (RuntimeException | Error alsoFailed) {
                if (alsoFailed != failed) {
                    failed.addSuppressed(alsoFailed);
                }
            }
            throw failed;
        }
    }
    private static final class VerifiedFaceStream extends ByteArrayInputStream {
        private VerifiedFaceStream(byte[] bytes) {
            super(bytes);
        }
        private byte[] takeUntouched() {
            if (pos != 0 || mark != 0 || count != buf.length || buf.length == 0) {
                return null;
            }
            pos = count;
            return buf;
        }
    }
    // Canonical bytes of a regular font folder file; escapes throw.
    private byte[] servedFace(Path file) throws IOException {
        if (!library.contains(file)) {
            throw new IOException("font file is outside the font folder");
        }
        BasicFileAttributes own = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (own.isSymbolicLink() || own.isOther() || !own.isRegularFile()) {
            throw new IOException("font file is not a regular file");
        }
        try (SeekableByteChannel channel = Files.newByteChannel(file, READ_NO_LINKS)) {
            if (!library.contains(file)) {
                throw new IOException("font file is outside the font folder");
            }
            return FontGuard.admitBytes(Channels.newInputStream(channel), channel.size());
        }
    }
    @Override
    public void listResources(PackType type, String namespace, String prefix,
                              PackResources.ResourceOutput output) {
        if (type != PackType.CLIENT_RESOURCES) {
            return;
        }
        if (DEFAULT_NAMESPACE.equals(namespace)) {
            Selection requested = selection.get();
            Face face = overriding(requested);
            if (face != null && DEFAULT_PATH.startsWith(prefix)) {
                output.accept(
                        Identifier.fromNamespaceAndPath(DEFAULT_NAMESPACE, DEFAULT_PATH),
                        () -> stream(defaultFontDefinition(face, requested)));
            }
            return;
        }
        if (!NAMESPACE.equals(namespace)) {
            return;
        }
        // Every face stays listed: live lettering needs each definition.
        for (Face face : library.faces()) {
            String path = definitionPath(face.id());
            if (!path.startsWith(prefix)) {
                continue;
            }
            Identifier definition = Identifier.fromNamespaceAndPath(NAMESPACE, path);
            output.accept(definition, () -> stream(ownFontDefinition(face)));
        }
    }
    // Claims minecraft only when overriding.
    @Override
    public Set<String> getNamespaces(PackType type) {
        if (type != PackType.CLIENT_RESOURCES) {
            return Set.of();
        }
        return overriding(selection.get()) == null ? OURS : OURS_AND_VANILLAS;
    }
    @Override
    public void close() {
    }
    private static InputStream stream(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }
}
