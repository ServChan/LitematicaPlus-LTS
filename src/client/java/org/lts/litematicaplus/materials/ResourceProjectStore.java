package org.lts.litematicaplus.materials;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.loader.api.FabricLoader;
import org.lts.litematicaplus.LitematicaPlusClient;
import org.lts.litematicaplus.util.AtomicFilePersistence;
import org.lts.litematicaplus.util.JsonSchema;
import org.lts.litematicaplus.util.Workers;

public final class ResourceProjectStore {
    private static final int VERSION = 1;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private record Document(int version, ResourceProject project) {
    }

    private final Path path;
    private final Path backup;
    // Accessed only by the single Workers.save() queue.
    private boolean loaded;

    private static final class InvalidProject extends IOException {
        InvalidProject(Path file, Throwable cause) {
            super("Invalid resource project: " + file, cause);
        }
    }

    public ResourceProjectStore(String key) {
        this(FabricLoader.getInstance().getConfigDir().resolve("litematica-plus-resource-projects")
                .resolve(fileKey(key) + ".json"));
    }

    ResourceProjectStore(Path path) {
        this.path = path;
        this.backup = this.path.resolveSibling(this.path.getFileName() + ".bak");
    }

    private static String fileKey(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    public CompletableFuture<ResourceProject> load() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                this.loaded = false;
                ResourceProject project = readOrRecover();
                this.loaded = true;
                return project;
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }, Workers.save());
    }

    private ResourceProject readOrRecover() throws IOException {
        try {
            return read(this.path);
        } catch (NoSuchFileException | InvalidProject failure) {
            ResourceProject restored;
            try {
                restored = read(this.backup);
            } catch (NoSuchFileException missingBackup) {
                if (failure instanceof NoSuchFileException) {
                    return ResourceProject.empty();
                }
                throw failure;
            }
            AtomicFilePersistence.restoreBackup(this.path, this.backup);
            return restored;
        }
    }

    private static ResourceProject read(Path file) throws IOException {
        String json = Files.readString(file, StandardCharsets.UTF_8);
        try {
            JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (JsonSchema.newer(root, "version", VERSION)) {
                throw new IOException("Newer resource project: " + file);
            }
            Document document = GSON.fromJson(root, Document.class);
            if (document.version() != VERSION || document.project() == null) {
                throw new InvalidProject(file, null);
            }
            for (ResourceProject.Change change : document.project().history()) {
                if (change.action() == null) {
                    throw new IOException("Unsupported resource project history action: " + file);
                }
                if (change.subject() == null || change.detail() == null) {
                    throw new InvalidProject(file, null);
                }
            }
            return document.project();
        } catch (RuntimeException exception) {
            throw new InvalidProject(file, exception);
        }
    }

    public CompletableFuture<Void> save(ResourceProject project) {
        return CompletableFuture.runAsync(() -> {
            try {
                if (!this.loaded) {
                    readOrRecover();
                    this.loaded = true;
                }
                AtomicFilePersistence.write(this.path, this.backup, GSON.toJson(new Document(VERSION, project)));
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }, Workers.save());
    }

    public static CompletableFuture<Path> export(String title, ResourceProject project) {
        LocalDateTime now = LocalDateTime.now();
        MaterialExport.Format format = MaterialExport.Format.XLSX;
        Path file = MaterialExport.directory().resolve(MaterialExport.fileName(title + " - RM", now, format));
        return CompletableFuture.supplyAsync(() -> {
            try {
                return MaterialExport.writeUnique(file, List::of, output -> workbook(project).write(output));
            } catch (IOException exception) {
                LitematicaPlusClient.LOGGER.warn("Could not write resource project workbook {}", file, exception);
                throw new UncheckedIOException(exception);
            }
        }, Workers.writer());
    }

    static XlsxWriter workbook(ResourceProject project) {
        XlsxWriter workbook = new XlsxWriter();
        XlsxWriter.Sheet sheet = workbook.sheet("Ресурсы").widths(34, 40, 23, 18, 14, 14, 16, 15, 22)
                .header("Название блока/предмета", "Minecraft ID", "Количество для сбора", "Количество стаков",
                        "Собрано", "Осталось", "Размер стака", "Вес нагрузки", "Ответственный");
        for (ResourceProject.Resource resource : project.resources()) {
            long required = resource.required();
            int stackSize = resource.stackSize();
            long stacks = required / stackSize + (required % stackSize == 0L ? 0L : 1L);
            sheet.row(resource.name(), resource.id(), required, stacks, resource.collected(), resource.remaining(),
                    stackSize, resource.weight(), resource.collector());
        }
        return workbook;
    }
}
