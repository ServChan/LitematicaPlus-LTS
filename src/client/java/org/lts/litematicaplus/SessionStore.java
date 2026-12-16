package org.lts.litematicaplus;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.loader.api.FabricLoader;
import org.lts.litematicaplus.util.AtomicFilePersistence;
import org.lts.litematicaplus.util.JsonSchema;
import org.lts.litematicaplus.util.Workers;

public final class SessionStore {
    static final int SCHEMA_VERSION = 1;
    private static final int MAX_SCOPES = 512;
    private static final int MAX_REMOVED_CELLS = 100_000;
    private static final int MAX_COLLECTED = 4096;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final SessionStore INSTANCE = new SessionStore(
            FabricLoader.getInstance().getConfigDir().resolve("litematica-plus-session.json"));

    public static final class PlacementData {
        public String id = "";
        public String name = "";
        public String file = "";
        public int x;
        public int y;
        public int z;
        public String rotation = "NONE";
        public String mirror = "NONE";
        public boolean enabled = true;
        public boolean locked;
        public String serverId = "";
        public List<String> disabledRegions = new ArrayList<>();
        public Map<String, String> replacements = new LinkedHashMap<>();
        public Map<String, Long> collected = new LinkedHashMap<>();
        public List<Long> removedCells = new ArrayList<>();
        public Map<String, String> editedCells = new LinkedHashMap<>();
        public Map<String, RegionData> regions = new LinkedHashMap<>();
        public GridData grid = new GridData();
        public int zoneColumns = 1;
        public int zoneRows = 1;
        public int zoneFloors = 1;
        public Map<String, String> zoneClaims = new LinkedHashMap<>();
    }

    public static final class RegionData {
        public int x;
        public int y;
        public int z;
        public String rotation = "NONE";
        public String mirror = "NONE";
    }

    public static final class GridData {
        public int negativeX;
        public int positiveX;
        public int negativeY;
        public int positiveY;
        public int negativeZ;
        public int positiveZ;
        public int stepX;
        public int stepY;
        public int stepZ;
    }

    public static final class LayerData {
        public String mode = "ALL";
        public String axis = "Y";
        public int single;
        public int min;
        public int max;
        public boolean clipEnabled;
        public boolean clipX;
        public int clipMinX;
        public int clipMaxX;
        public boolean clipZ;
        public int clipMinZ;
        public int clipMaxZ;
    }

    public static final class BoxData {
        public String name = "";
        public int[] a;
        public int[] b;
    }

    public static final class AreaData {
        public String name = "";
        public List<BoxData> boxes = new ArrayList<>();
        public int selected;
    }

    public static final class ScopeData {
        public List<PlacementData> placements = new ArrayList<>();
        public String selectedPlacement = "";
        public LayerData layer = new LayerData();
        public AreaData area = new AreaData();
        public String toolMode = "";
        public List<String> hiddenBlocks = new ArrayList<>();
    }

    private static final class FileData {
        int schemaVersion = SCHEMA_VERSION;
        Map<String, ScopeData> scopes = new LinkedHashMap<>();

        FileData snapshot() {
            FileData copy = new FileData();
            copy.schemaVersion = this.schemaVersion;
            copy.scopes = new LinkedHashMap<>(this.scopes);
            return copy;
        }
    }

    private final Path path;
    private final Path backup;
    private FileData data = new FileData();
    private boolean readOnly;
    private boolean loaded;
    private boolean preserveBackup;
    private volatile boolean retry;
    private final AtomicReference<FileData> pending = new AtomicReference<>();

    SessionStore(Path path) {
        this.path = path;
        this.backup = path.resolveSibling(path.getFileName() + ".bak");
    }

    public static SessionStore get() {
        return INSTANCE;
    }

    public synchronized void load() {
        this.loaded = true;
        FileData primary = read(this.path);
        if (primary != null) {
            accept(primary);
            return;
        }
        FileData recovered = read(this.backup);
        if (recovered != null) {
            if (recovered.schemaVersion > SCHEMA_VERSION) {
                accept(recovered);
                return;
            }
            try {
                AtomicFilePersistence.restoreBackup(this.path, this.backup);
            } catch (IOException exception) {
                this.preserveBackup = true;
                LitematicaPlusClient.LOGGER.warn("Could not restore session backup {}", this.backup, exception);
            }
            accept(recovered);
            return;
        }
        try {
            AtomicFilePersistence.quarantine(this.path);
        } catch (IOException exception) {
            this.readOnly = true;
            LitematicaPlusClient.LOGGER.warn("Could not set aside unreadable session file {}; keeping it read-only",
                    this.path, exception);
        }
        this.data = new FileData();
    }

    public synchronized boolean readOnly() {
        return this.readOnly;
    }

    public synchronized List<String> worldProfiles(String address) {
        String prefix = address + "|";
        return data.scopes.keySet().stream().filter(key -> key.startsWith(prefix)).map(key -> {
            String scope = key.substring(prefix.length());
            int end = scope.indexOf('|');
            if (end < 0) {
                return "legacy";
            }
            String profile = scope.substring(0, end);
            return profile.startsWith("world:") ? profile.substring(6) : profile;
        }).distinct().sorted().toList();
    }

    public synchronized ScopeData scope(String key) {
        return scope(key, null);
    }

    public synchronized ScopeData scope(String key, String fallback) {
        if (!this.loaded) {
            load();
        }
        ScopeData scope = this.data.scopes.get(key);
        if (scope == null && fallback != null && !fallback.equals(key)) {
            scope = this.data.scopes.get(fallback);
        }
        return sanitize(scope == null ? new ScopeData() : copy(scope));
    }

    public synchronized void save(String key, ScopeData scope) {
        if (key == null || key.isBlank()) {
            return;
        }
        if (!this.loaded) {
            load();
        }
        if (this.readOnly) {
            return;
        }
        ScopeData clean = sanitize(copy(scope));
        ScopeData previous = this.data.scopes.get(key);
        if (!this.retry && previous != null && GSON.toJson(previous).equals(GSON.toJson(clean))) {
            return;
        }
        this.data.scopes.remove(key);
        this.data.scopes.put(key, clean);
        while (this.data.scopes.size() > MAX_SCOPES) {
            String oldest = this.data.scopes.keySet().iterator().next();
            this.data.scopes.remove(oldest);
        }
        this.pending.set(this.data.snapshot());
        enqueueWrite();
    }

    void retryPending() {
        if (this.retry) {
            enqueueWrite();
        }
    }

    private void enqueueWrite() {
        try {
            Workers.writer().execute(this::flushBlocking);
        } catch (RejectedExecutionException exception) {
            this.retry = true;
        }
    }

    synchronized void saveBlocking(String key, ScopeData scope) {
        if (key == null || key.isBlank()) {
            return;
        }
        if (!this.loaded) {
            load();
        }
        if (this.readOnly) {
            return;
        }
        this.data.scopes.put(key, sanitize(copy(scope)));
        synchronized (this.path) {
            this.pending.set(this.data.snapshot());
            flushBlocking();
        }
    }

    void flushBlocking() {
        synchronized (this.path) {
            FileData snapshot = this.pending.getAndSet(null);
            if (snapshot == null) {
                return;
            }
            try {
                AtomicFilePersistence.write(this.path, this.preserveBackup ? null : this.backup, GSON.toJson(snapshot));
                this.preserveBackup = false;
                this.retry = false;
            } catch (IOException | RuntimeException exception) {
                this.pending.compareAndSet(null, snapshot);
                this.retry = true;
                LitematicaPlusClient.LOGGER.error("Could not save session {}", this.path, exception);
            }
        }
    }

    private void accept(FileData loadedData) {
        if (loadedData.schemaVersion > SCHEMA_VERSION) {
            this.readOnly = true;
            LitematicaPlusClient.LOGGER.warn("Session file {} was written by a newer version; keeping it read-only", this.path);
        }
        if (loadedData.scopes == null) {
            loadedData.scopes = new LinkedHashMap<>();
        }
        loadedData.scopes.entrySet().removeIf(entry -> entry.getKey() == null || entry.getValue() == null);
        for (Map.Entry<String, ScopeData> entry : loadedData.scopes.entrySet()) {
            entry.setValue(sanitize(entry.getValue()));
        }
        loadedData.schemaVersion = Math.max(loadedData.schemaVersion, SCHEMA_VERSION);
        this.data = loadedData;
    }

    private static FileData read(Path file) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try (Reader reader = Files.newBufferedReader(file)) {
            JsonElement document = JsonParser.parseReader(reader);
            if (!(document instanceof JsonObject root)) {
                return null;
            }
            JsonElement scopes = root.get("scopes");
            if (!JsonSchema.newer(root, "schemaVersion", SCHEMA_VERSION)) {
                return scopes != null && scopes.isJsonObject() ? GSON.fromJson(root, FileData.class) : null;
            }
            FileData future;
            try {
                future = GSON.fromJson(root, FileData.class);
            } catch (RuntimeException incompatibleFields) {
                future = new FileData();
            }
            future.schemaVersion = Math.max(SCHEMA_VERSION + 1, future.schemaVersion);
            return future;
        } catch (IOException | RuntimeException exception) {
            LitematicaPlusClient.LOGGER.warn("Could not read session file {}", file, exception);
            return null;
        }
    }

    private static ScopeData copy(ScopeData scope) {
        return GSON.fromJson(GSON.toJson(scope), ScopeData.class);
    }

    static ScopeData sanitize(ScopeData scope) {
        if (scope.placements == null) {
            scope.placements = new ArrayList<>();
        }
        scope.placements.removeIf(entry -> entry == null || entry.id == null || entry.id.isBlank()
                || entry.file == null || entry.file.isBlank());
        for (PlacementData entry : scope.placements) {
            entry.name = limit(entry.name, 96);
            entry.file = limit(entry.file, 4096);
            entry.rotation = entry.rotation == null ? "NONE" : entry.rotation;
            entry.mirror = entry.mirror == null ? "NONE" : entry.mirror;
            entry.serverId = entry.serverId == null ? "" : entry.serverId;
            if (entry.disabledRegions == null) {
                entry.disabledRegions = new ArrayList<>();
            }
            entry.disabledRegions.removeIf(name -> name == null);
            if (entry.replacements == null) {
                entry.replacements = new LinkedHashMap<>();
            }
            entry.replacements.entrySet().removeIf(pair -> pair.getKey() == null || pair.getValue() == null);
            if (entry.collected == null) {
                entry.collected = new LinkedHashMap<>();
            }
            entry.collected.entrySet().removeIf(pair -> pair.getKey() == null || pair.getValue() == null
                    || pair.getValue() == 0L || pair.getValue() < -1L);
            if (entry.collected.size() > MAX_COLLECTED) {
                Map<String, Long> kept = new LinkedHashMap<>();
                entry.collected.entrySet().stream().limit(MAX_COLLECTED).forEach(pair -> kept.put(pair.getKey(), pair.getValue()));
                entry.collected = kept;
            }
            if (entry.removedCells == null) {
                entry.removedCells = new ArrayList<>();
            }
            entry.removedCells.removeIf(cell -> cell == null);
            if (entry.removedCells.size() > MAX_REMOVED_CELLS) {
                entry.removedCells = new ArrayList<>(entry.removedCells.subList(0, MAX_REMOVED_CELLS));
            }
            if (entry.editedCells == null) {
                entry.editedCells = new LinkedHashMap<>();
            }
            entry.editedCells.entrySet().removeIf(pair -> pair.getKey() == null || pair.getValue() == null);
            if (entry.editedCells.size() > MAX_REMOVED_CELLS) {
                Map<String, String> kept = new LinkedHashMap<>();
                entry.editedCells.entrySet().stream().limit(MAX_REMOVED_CELLS)
                        .forEach(pair -> kept.put(pair.getKey(), pair.getValue()));
                entry.editedCells = kept;
            }
        }
        scope.selectedPlacement = scope.selectedPlacement == null ? "" : scope.selectedPlacement;
        scope.toolMode = scope.toolMode == null ? "" : scope.toolMode;
        if (scope.hiddenBlocks == null) {
            scope.hiddenBlocks = new ArrayList<>();
        }
        scope.hiddenBlocks.removeIf(id -> id == null);
        if (scope.layer == null) {
            scope.layer = new LayerData();
        }
        scope.layer.mode = scope.layer.mode == null ? "ALL" : scope.layer.mode;
        scope.layer.axis = scope.layer.axis == null ? "Y" : scope.layer.axis;
        if (scope.area == null) {
            scope.area = new AreaData();
        }
        scope.area.name = limit(scope.area.name, 96);
        if (scope.area.boxes == null) {
            scope.area.boxes = new ArrayList<>();
        }
        scope.area.boxes.removeIf(box -> box == null || box.a != null && box.a.length != 3
                || box.b != null && box.b.length != 3);
        for (BoxData box : scope.area.boxes) {
            box.name = limit(box.name, 64);
        }
        scope.area.selected = Math.max(0, Math.min(scope.area.selected, Math.max(0, scope.area.boxes.size() - 1)));
        return scope;
    }

    private static String limit(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
