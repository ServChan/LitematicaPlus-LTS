package org.lts.litematicaplus.schematic;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import org.lts.litematicaplus.util.AtomicFilePersistence;
import org.lts.litematicaplus.util.LocalizedException;

public final class SchematicIo {
    public static final String LITEMATIC_EXTENSION = ".litematic";
    private static final long NBT_QUOTA = 1L << 30;

    private SchematicIo() {
    }

    public static boolean isSupported(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(LITEMATIC_EXTENSION) || name.endsWith(".nbt") || name.endsWith(".schem")
                || name.endsWith(".schematic") || name.endsWith(AxiomBlueprintCodec.EXTENSION);
    }

    public static String baseName(Path path) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    public static boolean isBlueprint(Path path) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(AxiomBlueprintCodec.EXTENSION);
    }

    public static Schematic read(Path path) throws IOException {
        if (isBlueprint(path)) {
            try (InputStream input = new BufferedInputStream(Files.newInputStream(path))) {
                return AxiomBlueprintCodec.read(input, baseName(path));
            }
        }
        CompoundTag root;
        try {
            root = NbtIo.readCompressed(path, NbtAccounter.create(NBT_QUOTA));
        } catch (RuntimeException exception) {
            throw new LocalizedException("litematicaplus.error.unreadable", "Unreadable NBT in " + path.getFileName(), exception);
        }
        String fallback = baseName(path);
        Schematic schematic;
        try {
            if (root.contains("Regions") && root.contains("Version")) {
                schematic = LitematicCodec.read(root);
            } else if (McEditCodec.matches(root)) {
                schematic = McEditCodec.read(root, fallback);
            } else if (SpongeCodec.matches(root)) {
                schematic = SpongeCodec.read(root, fallback);
            } else if (VanillaStructureCodec.matches(root)) {
                schematic = VanillaStructureCodec.read(root, fallback);
            } else {
                throw new LocalizedException("litematicaplus.error.not_schematic", "Unsupported schematic format: " + path.getFileName());
            }
        } catch (RuntimeException exception) {
            throw new LocalizedException("litematicaplus.error.corrupt", "Corrupt schematic " + path.getFileName() + ": " + exception.getMessage(), exception);
        }
        if (schematic.metadata().name.isBlank()) {
            schematic.metadata().name = fallback;
        }
        return schematic;
    }

    public static SchematicMetadata readMetadata(Path path) throws IOException {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (isBlueprint(path)) {
            return read(path).metadata().copy();
        }
        if (!name.endsWith(LITEMATIC_EXTENSION)) {
            SchematicMetadata metadata = new SchematicMetadata();
            metadata.name = baseName(path);
            metadata.format = name.endsWith(".schem") ? "sponge" : name.endsWith(".schematic") ? "mcedit" : "structure";
            readDimensions(path, metadata);
            return metadata;
        }
        CollectFields visitor = new CollectFields(
                new FieldSelector(CompoundTag.TYPE, "Metadata"),
                new FieldSelector(IntTag.TYPE, "Version"),
                new FieldSelector(IntTag.TYPE, "MinecraftDataVersion"));
        try {
            NbtIo.parseCompressed(path, visitor, NbtAccounter.create(NBT_QUOTA));
        } catch (RuntimeException exception) {
            throw new LocalizedException("litematicaplus.error.unreadable", "Unreadable NBT in " + path.getFileName(), exception);
        }
        Tag result = visitor.getResult();
        if (!(result instanceof CompoundTag root)) {
            throw new LocalizedException("litematicaplus.error.not_schematic", "Not a litematic file: " + path.getFileName());
        }
        SchematicMetadata metadata = LitematicCodec.readMetadataOnly(root);
        if (metadata.name.isBlank()) {
            metadata.name = baseName(path);
        }
        return metadata;
    }

    private static void readDimensions(Path path, SchematicMetadata metadata) {
        CollectFields visitor = switch (metadata.format) {
            case "structure" -> new CollectFields(new FieldSelector(ListTag.TYPE, "size"),
                    new FieldSelector(CompoundTag.TYPE, EmbeddedPlacement.CONTAINER_KEY));
            case "mcedit" -> new CollectFields(new FieldSelector(ShortTag.TYPE, "Width"),
                    new FieldSelector(ShortTag.TYPE, "Height"), new FieldSelector(ShortTag.TYPE, "Length"),
                    new FieldSelector(CompoundTag.TYPE, EmbeddedPlacement.CONTAINER_KEY));
            default -> new CollectFields(new FieldSelector(ShortTag.TYPE, "Width"),
                    new FieldSelector(ShortTag.TYPE, "Height"), new FieldSelector(ShortTag.TYPE, "Length"),
                    new FieldSelector("Schematic", ShortTag.TYPE, "Width"),
                    new FieldSelector("Schematic", ShortTag.TYPE, "Height"),
                    new FieldSelector("Schematic", ShortTag.TYPE, "Length"),
                    new FieldSelector(CompoundTag.TYPE, "Metadata"),
                    new FieldSelector("Schematic", CompoundTag.TYPE, "Metadata"));
        };
        try {
            NbtIo.parseCompressed(path, visitor, NbtAccounter.create(NBT_QUOTA));
        } catch (IOException | RuntimeException exception) {
            return;
        }
        if (!(visitor.getResult() instanceof CompoundTag root)) {
            return;
        }
        int x;
        int y;
        int z;
        CompoundTag body = root.getCompound("Schematic").orElse(root);
        metadata.placement = EmbeddedPlacement.readFrom("sponge".equals(metadata.format)
                ? body.getCompoundOrEmpty("Metadata") : root);
        if (body.contains("Width")) {
            x = body.getShortOr("Width", (short) 0) & 0xFFFF;
            y = body.getShortOr("Height", (short) 0) & 0xFFFF;
            z = body.getShortOr("Length", (short) 0) & 0xFFFF;
        } else {
            ListTag size = root.getListOrEmpty("size");
            if (size.size() != 3) {
                return;
            }
            x = size.getIntOr(0, 0);
            y = size.getIntOr(1, 0);
            z = size.getIntOr(2, 0);
        }
        if (x > 0 && y > 0 && z > 0) {
            metadata.enclosingX = x;
            metadata.enclosingY = y;
            metadata.enclosingZ = z;
            metadata.totalVolume = (long) x * y * z;
            metadata.regionCount = 1;
        }
    }

    public static void write(Path path, Schematic schematic) throws IOException {
        write(path, schematic, true);
    }

    public static void writeNew(Path path, Schematic schematic) throws IOException {
        write(path, schematic, false);
    }

    private static void write(Path path, Schematic schematic, boolean replace) throws IOException {
        requireKnownBlocks(schematic);
        SchematicExport.Format format = SchematicExport.Format.of(path.getFileName().toString());
        if (format == SchematicExport.Format.BLUEPRINT) {
            writeBlueprint(path, schematic, replace);
            return;
        }
        writeRoot(path, format == null ? LitematicCodec.write(schematic) : SchematicExport.encode(schematic, format), replace);
    }

    public static void requireKnownBlocks(Schematic schematic) throws LocalizedException {
        int unknown = schematic.metadata().unknownStates;
        if (unknown > 0) {
            throw new LocalizedException("litematicaplus.error.export_unknown_blocks",
                    "Cannot save schematic with " + unknown + " unknown block states", unknown);
        }
    }

    private static void writeBlueprint(Path path, Schematic schematic, boolean replace) throws IOException {
        Path temp = temporaryInTargetDirectory(path);
        try {
            try (OutputStream output = new BufferedOutputStream(Files.newOutputStream(temp))) {
                AxiomBlueprintCodec.write(output, schematic);
            }
            publish(temp, path, replace);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static boolean canEmbedPlacement(Path path) {
        return isSupported(path);
    }

    public static void embedPlacement(Path path, EmbeddedPlacement placement) throws IOException {
        if (!canEmbedPlacement(path)) {
            throw new LocalizedException("litematicaplus.error.embed_format",
                    "Not a schematic file, the placement was not written: " + path.getFileName());
        }
        if (isBlueprint(path)) {
            writeBytes(path, AxiomBlueprintCodec.withPlacement(Files.readAllBytes(path), placement));
            return;
        }
        CompoundTag root;
        try {
            root = NbtIo.readCompressed(path, NbtAccounter.create(NBT_QUOTA));
        } catch (RuntimeException exception) {
            throw new LocalizedException("litematicaplus.error.unreadable", "Unreadable NBT in " + path.getFileName(), exception);
        }
        if (root.contains("Regions") && root.contains("Version")) {
            putIntoMetadata(root, placement);
        } else if (McEditCodec.matches(root) || VanillaStructureCodec.matches(root)) {
            EmbeddedPlacement.writeTo(root, placement);
        } else if (SpongeCodec.matches(root)) {
            putIntoMetadata(root.getCompound("Schematic").orElse(root), placement);
        } else {
            throw new LocalizedException("litematicaplus.error.embed_format",
                    "Not a schematic file, the placement was not written: " + path.getFileName());
        }
        writeRoot(path, root, true);
    }

    private static void putIntoMetadata(CompoundTag holder, EmbeddedPlacement placement) {
        CompoundTag metadata = holder.getCompoundOrEmpty("Metadata");
        EmbeddedPlacement.writeTo(metadata, placement);
        holder.put("Metadata", metadata);
    }

    private static void writeBytes(Path path, byte[] bytes) throws IOException {
        Path temp = temporaryInTargetDirectory(path);
        try {
            Files.write(temp, bytes);
            publish(temp, path, true);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static Path export(Path source, SchematicExport.Format format) throws IOException {
        return export(source, format, source.toAbsolutePath().getParent());
    }

    public static Path export(Path source, SchematicExport.Format format, Path directory) throws IOException {
        return export(source, format, directory, false);
    }

    public static Path export(Path source, SchematicExport.Format format, Path directory, boolean includePlacement)
            throws IOException {
        Schematic schematic = read(source);
        if (!includePlacement) {
            schematic.metadata().placement = null;
        }
        String base = baseName(source);
        for (int suffix = 1; suffix > 0; suffix++) {
            Path target = directory.resolve(base + (suffix == 1 ? "" : "_" + suffix) + format.extension());
            if (Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try {
                writeNew(target, schematic);
                return target;
            } catch (FileAlreadyExistsException exception) {
                // A concurrent export or application won this filename; never replace it.
            }
        }
        throw new IOException("No free export filename for " + base);
    }

    private static Path temporaryInTargetDirectory(Path path) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        return Files.createTempFile(parent, ".litematica-write-", ".tmp");
    }

    private static void publish(Path temp, Path path, boolean replace) throws IOException {
        if (replace) {
            AtomicFilePersistence.replace(temp, path);
        } else {
            // ATOMIC_MOVE may overwrite even without REPLACE_EXISTING; plain move must not.
            Files.move(temp, path);
        }
    }

    private static void writeRoot(Path path, CompoundTag root, boolean replace) throws IOException {
        Path temp = temporaryInTargetDirectory(path);
        try {
            NbtIo.writeCompressed(root, temp);
            publish(temp, path, replace);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
