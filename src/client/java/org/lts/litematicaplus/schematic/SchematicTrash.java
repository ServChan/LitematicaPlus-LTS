package org.lts.litematicaplus.schematic;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Type;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.FabricLoader;
import org.lts.litematicaplus.LitematicaPlusClient;
import org.lts.litematicaplus.util.AtomicFilePersistence;

public final class SchematicTrash {
    public static final int KEEP_DAYS = 30;
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;
    private static final String INDEX = "index.json";
    private static final int MAX_SUFFIX = 999;
    private static final Pattern SLOT = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}_[0-9]{2}-[0-9]{2}-[0-9]{2}(-[0-9]{1,3})?");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")
            .withZone(ZoneId.systemDefault());
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Type LIST = new TypeToken<List<Item>>() { }.getType();

    public static final class Item {
        public String id = "";
        public String name = "";
        public String original = "";
        public long deletedAt;
        public long size;

        public long expiresAt() {
            return this.deletedAt + KEEP_DAYS * DAY_MS;
        }

        public int daysLeft(long now) {
            long left = expiresAt() - now;
            return left <= 0L ? 0 : (int) Math.min(KEEP_DAYS, (left + DAY_MS - 1L) / DAY_MS);
        }

        public Path originalPath() {
            try {
                return this.original.isEmpty() ? null : Path.of(this.original);
            } catch (InvalidPathException exception) {
                return null;
            }
        }
    }

    private static SchematicTrash global;

    private final Path root;
    private List<Item> items;
    private boolean preserveBackup;

    public static synchronized SchematicTrash global() {
        if (global == null) {
            global = new SchematicTrash(FabricLoader.getInstance().getGameDir().resolve("litematica-plus").resolve("trash"));
        }
        return global;
    }

    public SchematicTrash(Path root) {
        this.root = root;
    }

    public Path root() {
        return this.root;
    }

    public synchronized List<Item> items() {
        load();
        List<Item> present = new ArrayList<>();
        for (Item item : this.items) {
            try {
                if (Files.isRegularFile(checkedFile(item), LinkOption.NOFOLLOW_LINKS)) {
                    present.add(item);
                }
            } catch (IOException ignored) {
                // Inaccessible entries must not be offered for deletion.
            }
        }
        present.sort(Comparator.comparingLong((Item item) -> item.deletedAt).reversed());
        return present;
    }

    public synchronized int count() {
        return items().size();
    }

    public Path stored(Item item) {
        return this.root.resolve(item.id).resolve(item.name);
    }

    public synchronized Item trash(Path file, long now) throws IOException {
        load();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !SchematicIo.isSupported(file)) {
            throw new IOException("Not a regular schematic: " + file);
        }
        String base = STAMP.format(Instant.ofEpochMilli(now));
        String id = base;
        for (int suffix = 2; Files.exists(this.root.resolve(id)) || contains(id); suffix++) {
            if (suffix > MAX_SUFFIX) {
                throw new IOException("Too many deletions in one second");
            }
            id = base + "-" + suffix;
        }
        Path folder = this.root.resolve(id);
        Files.createDirectories(this.root);
        Files.createDirectory(folder);
        Item item = new Item();
        item.id = id;
        item.name = file.getFileName().toString();
        item.original = file.toAbsolutePath().normalize().toString();
        item.deletedAt = now;
        item.size = Files.size(file);
        this.items.add(item);
        try {
            // Reserve the index row first: a failed write must never strand the source.
            save();
            Files.move(file, folder.resolve(item.name));
            return item;
        } catch (IOException failure) {
            this.items.remove(item);
            try {
                removeEmptyFolder(folder);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    public synchronized Path restore(Item item, Path fallbackFolder) throws IOException {
        load();
        requireCurrent(item);
        Path source = checkedFile(item);
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Missing in the trash: " + source);
        }
        Path original = item.originalPath();
        Path folder = original != null && original.getParent() != null && Files.isDirectory(original.getParent())
                ? original.getParent() : fallbackFolder;
        Files.createDirectories(folder);
        Path target = free(folder.resolve(item.name));
        Files.move(source, target);
        this.items.remove(item);
        try {
            removeEmptyFolder(source.getParent());
            save();
        } catch (IOException exception) {
            // The file is already safe. Report the actual restore path, not a false failure.
            LitematicaPlusClient.LOGGER.warn("Restored {} but could not tidy the trash index", target, exception);
        }
        return target;
    }

    public synchronized void deleteForever(Item item) throws IOException {
        load();
        requireCurrent(item);
        removeFile(item);
        this.items.remove(item);
        save();
    }

    public synchronized int empty() throws IOException {
        load();
        int removed = 0;
        for (Item item : List.copyOf(this.items)) {
            removeFile(item);
            this.items.remove(item);
            removed++;
        }
        save();
        return removed;
    }

    public synchronized int purgeExpired(long now) {
        load();
        int removed = 0;
        for (Item item : List.copyOf(this.items)) {
            try {
                if (item.expiresAt() <= now || Files.notExists(checkedFile(item), LinkOption.NOFOLLOW_LINKS)) {
                    removeFile(item);
                    this.items.remove(item);
                    removed++;
                }
            } catch (IOException ignored) {
                // Retry inaccessible entries later.
            }
        }
        if (removed > 0) {
            try {
                save();
            } catch (IOException exception) {
                return removed;
            }
        }
        return removed;
    }

    static Path free(Path wanted) {
        if (!Files.exists(wanted)) {
            return wanted;
        }
        String name = wanted.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String stem = dot <= 0 ? name : name.substring(0, dot);
        String extension = dot <= 0 ? "" : name.substring(dot);
        for (int suffix = 2; suffix <= MAX_SUFFIX; suffix++) {
            Path candidate = wanted.resolveSibling(stem + " (" + suffix + ")" + extension);
            if (!Files.exists(candidate)) {
                return candidate;
            }
        }
        return wanted.resolveSibling(stem + " (" + System.currentTimeMillis() + ")" + extension);
    }

    private boolean contains(String id) {
        for (Item item : this.items) {
            if (item.id.equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static boolean valid(Item item) {
        if (item == null || item.id == null || !SLOT.matcher(item.id).matches() || item.name == null
                || item.name.isBlank() || item.name.contains("/") || item.name.contains("\\")) {
            return false;
        }
        try {
            Path name = Path.of(item.name);
            return name.getRoot() == null && SchematicIo.isSupported(name);
        } catch (InvalidPathException exception) {
            return false;
        }
    }

    private void requireCurrent(Item item) throws IOException {
        if (!this.items.contains(item)) {
            throw new IOException("Stale trash item");
        }
    }

    private Path checkedFile(Item item) throws IOException {
        if (!valid(item)) {
            throw new IOException("Invalid trash item");
        }
        Path file = stored(item);
        Path folder = file.getParent();
        if (!Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)
                && (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)
                || !folder.toRealPath().equals(this.root.toRealPath().resolve(item.id)))) {
            throw new IOException("Invalid trash folder: " + folder);
        }
        return file;
    }

    private void removeFile(Item item) throws IOException {
        Path file = checkedFile(item);
        if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Not a regular file: " + file);
            }
            Files.delete(file);
        }
        removeEmptyFolder(file.getParent());
    }

    private static void removeEmptyFolder(Path folder) throws IOException {
        try {
            Files.deleteIfExists(folder);
        } catch (DirectoryNotEmptyException ignored) {
            // Other files are not ours to delete.
        }
    }

    private void load() {
        if (this.items != null) {
            return;
        }
        Path index = this.root.resolve(INDEX);
        List<Item> primary = readIndex(index);
        this.items = new ArrayList<>();
        if (primary != null) {
            addIndexItems(primary);
            return;
        }

        // Preserve the last good backup rather than rotating a broken main index over it.
        this.preserveBackup = true;
        List<Item> backup = readIndex(index.resolveSibling(INDEX + ".bak"));
        if (backup != null) {
            addIndexItems(backup);
        }
        recoverUnindexedFiles();
    }

    private static List<Item> readIndex(Path index) {
        if (!Files.isRegularFile(index, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try (Reader reader = Files.newBufferedReader(index)) {
            return GSON.fromJson(reader, LIST);
        } catch (IOException | JsonParseException exception) {
            return null;
        }
    }

    private void addIndexItems(List<Item> items) {
        for (Item item : items) {
            if (valid(item) && !contains(item.id)) {
                item.original = item.original == null ? "" : item.original;
                this.items.add(item);
            }
        }
    }

    private void recoverUnindexedFiles() {
        if (!Files.isDirectory(this.root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var folders = Files.newDirectoryStream(this.root)) {
            for (Path folder : folders) {
                String slot = folder.getFileName().toString();
                if (SLOT.matcher(slot).matches() && !contains(slot)
                        && Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
                    recoverSlot(folder, slot);
                }
            }
        } catch (IOException exception) {
            LitematicaPlusClient.LOGGER.warn("Could not list trash folders for recovery {}", this.root, exception);
        }
    }

    private void recoverSlot(Path folder, String slot) {
        try (var files = Files.newDirectoryStream(folder)) {
            Path candidate = null;
            for (Path file : files) {
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && SchematicIo.isSupported(file)) {
                    if (candidate != null) {
                        // Ambiguous folders are left untouched for manual recovery.
                        return;
                    }
                    candidate = file;
                }
            }
            if (candidate == null) {
                return;
            }
            Item item = new Item();
            item.id = slot;
            item.name = candidate.getFileName().toString();
            item.deletedAt = System.currentTimeMillis();
            item.size = Files.size(candidate);
            if (checkedFile(item).equals(candidate)) {
                this.items.add(item);
            }
        } catch (IOException exception) {
            // Leave an inaccessible slot and its contents alone.
        }
    }

    private void save() throws IOException {
        Files.createDirectories(this.root);
        Path index = this.root.resolve(INDEX);
        AtomicFilePersistence.write(index, this.preserveBackup ? null : index.resolveSibling(INDEX + ".bak"),
                GSON.toJson(this.items, LIST));
        this.preserveBackup = false;
    }
}
