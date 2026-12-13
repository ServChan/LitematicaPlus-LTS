package org.lts.litematicaplus.gui;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import org.lts.litematicaplus.LitematicaPlusClient;
import org.lts.litematicaplus.util.AtomicFilePersistence;
import org.lts.litematicaplus.util.Workers;

final class DeltaOutbox {
    record Delivery(UUID user, String url, String project, String item, long amount, String request, String error,
            String storage, long stock) {
        Map<String, ?> payload() {
            return this.storage == null
                    ? Map.of("id", this.project, "item", this.item, "amount", this.amount, "request", this.request)
                    : Map.of("id", this.project, "item", this.item, "amount", this.amount, "request", this.request,
                            "storage", this.storage, "stock", this.stock);
        }

        Delivery rejected(String reason) {
            return new Delivery(this.user, this.url, this.project, this.item, this.amount, this.request, reason,
                    this.storage, this.stock);
        }
    }

    private record Result(Delivery delivery, String error) {}
    private record Store(List<Delivery> deliveries) {}

    private static final Gson GSON = new Gson();
    private static final int LIMIT = 512;
    private static List<Delivery> entries = List.of();
    private static DeltaApi.Profile connection;
    private static UUID account;
    private static boolean loaded;
    private static boolean loadFailed;
    private static boolean writing;
    private static boolean sending;
    private static Result response;
    private static long retryAt;
    private static int retryTicks = 40;
    private static long ticks;
    private static long version;

    private DeltaOutbox() {}

    static void authorize(UUID user, DeltaApi.Profile profile) {
        if (!Objects.equals(account, user) || !Objects.equals(connection, profile)) {
            retryAt = 0;
            retryTicks = 40;
        }
        account = user;
        connection = profile;
    }

    static void revoke(DeltaApi.Profile profile) {
        if (Objects.equals(connection, profile)) {
            connection = null;
        }
    }

    static long version() {
        return version;
    }

    static DeltaApi.Profile connection(UUID user) {
        return Objects.equals(account, user) ? connection : null;
    }

    static List<Delivery> entries(UUID user, DeltaApi.Profile profile, String project) {
        if (profile == null) {
            return List.of();
        }
        return entries.stream().filter(entry -> entry.user().equals(user) && entry.url().equals(profile.url())
                && (project == null || entry.project().equals(project))).toList();
    }

    static boolean loadFailed() {
        return loadFailed;
    }

    static boolean writable() {
        return loaded && !writing;
    }

    static void enqueue(Minecraft minecraft, DeltaApi.Profile profile, String project, String item, long amount,
            Consumer<Boolean> done) {
        enqueue(minecraft, profile, project, item, amount, null, 0, done);
    }

    static void enqueue(Minecraft minecraft, DeltaApi.Profile profile, String project, String item, long amount,
            String storage, long stock, Consumer<Boolean> done) {
        if (!writable() || entries.size() >= LIMIT) {
            done.accept(false);
            return;
        }
        Delivery entry = new Delivery(minecraft.getUser().getProfileId(), profile.url(), project, item,
                amount, UUID.randomUUID().toString(), "", storage, stock);
        List<Delivery> next = new ArrayList<>(entries);
        next.add(entry);
        save(minecraft, next, done);
    }

    static void dismiss(Minecraft minecraft, Delivery entry, Consumer<Boolean> done) {
        if (!writable() || entry.error().isEmpty()) {
            done.accept(false);
            return;
        }
        save(minecraft, entries.stream().filter(row -> !row.request().equals(entry.request())).toList(), done);
    }

    static void tick(Minecraft minecraft) {
        ++ticks;
        if (writing || ticks < retryAt) {
            return;
        }
        if (!loaded) {
            load(minecraft);
            return;
        }
        if (response != null) {
            Result result = response;
            List<Delivery> next = new ArrayList<>(entries);
            int index = next.indexOf(result.delivery());
            if (index >= 0) {
                if (result.error().isEmpty()) {
                    next.remove(index);
                } else {
                    next.set(index, result.delivery().rejected(result.error()));
                }
            }
            save(minecraft, next, saved -> {
                if (saved) {
                    response = null;
                } else {
                    retryAt = ticks + 100;
                }
            });
            return;
        }
        if (sending || connection == null || !minecraft.getUser().getProfileId().equals(account)) {
            return;
        }
        DeltaApi.Profile current = connection;
        entries.stream().filter(entry -> entry.user().equals(account) && entry.url().equals(current.url())
                && entry.error().isEmpty()).findFirst().ifPresent(entry -> send(minecraft, current, entry));
    }

    private static void send(Minecraft minecraft, DeltaApi.Profile profile, Delivery entry) {
        sending = true;
        Workers.io().execute(() -> {
            try {
                DeltaApi.Acknowledgment ack = DeltaApi.request(profile,
                        entry.storage() == null ? "deliver" : "deliver_storage", entry.payload(),
                        DeltaApi.Acknowledgment.class);
                if (ack == null || !entry.project().equals(ack.id())) {
                    throw new IOException("Invalid Delta delivery acknowledgment");
                }
                minecraft.execute(() -> finish(new Result(entry, "")));
            } catch (DeltaApi.Rejected error) {
                minecraft.execute(() -> {
                    if ("hidden".equals(error.code())) {
                        revoke(profile);
                        finish(null);
                    } else if (error.retryable()) {
                        finish(null);
                    } else {
                        finish(new Result(entry, error.code()));
                    }
                });
            } catch (IOException | RuntimeException error) {
                minecraft.execute(() -> finish(null));
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                minecraft.execute(() -> finish(null));
            }
        });
    }

    private static void finish(Result result) {
        sending = false;
        response = result;
        if (result == null) {
            retryAt = ticks + retryTicks;
            retryTicks = Math.min(600, retryTicks * 2);
        } else {
            retryAt = 0;
            retryTicks = 40;
        }
    }

    private static void load(Minecraft minecraft) {
        writing = true;
        Workers.io().execute(() -> {
            try {
                Path file = path();
                Store store = Files.isRegularFile(file) ? GSON.fromJson(Files.readString(file), Store.class)
                        : new Store(List.of());
                List<Delivery> restored = List.copyOf(store.deliveries());
                if (restored.stream().anyMatch(entry -> entry.user() == null || entry.url() == null
                        || entry.project() == null || entry.item() == null || entry.request() == null
                        || entry.error() == null || entry.amount() <= 0
                        || entry.storage() != null && (!entry.storage().matches("[a-f0-9]{64}") || entry.stock() < entry.amount()))) {
                    throw new IOException("Invalid Delta delivery queue entry");
                }
                minecraft.execute(() -> {
                    entries = restored;
                    loaded = true;
                    loadFailed = false;
                    writing = false;
                    ++version;
                });
            } catch (IOException | RuntimeException error) {
                minecraft.execute(() -> {
                    writing = false;
                    retryAt = ticks + 600;
                    if (!loadFailed) {
                        loadFailed = true;
                        ++version;
                        LitematicaPlusClient.LOGGER.warn("Could not read the Delta delivery queue", error);
                    }
                });
            }
        });
    }

    private static void save(Minecraft minecraft, List<Delivery> next, Consumer<Boolean> done) {
        writing = true;
        Workers.io().execute(() -> {
            try {
                AtomicFilePersistence.write(path(), null, GSON.toJson(new Store(next)));
                minecraft.execute(() -> {
                    entries = List.copyOf(next);
                    writing = false;
                    ++version;
                    done.accept(true);
                });
            } catch (IOException error) {
                minecraft.execute(() -> {
                    writing = false;
                    LitematicaPlusClient.LOGGER.warn("Could not save the Delta delivery queue", error);
                    done.accept(false);
                });
            }
        });
    }

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("litematica-plus-delta-deliveries.json");
    }
}
