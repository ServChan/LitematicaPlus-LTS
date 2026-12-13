package org.lts.litematicaplus.gui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import org.lts.litematicaplus.materials.ContainerHub;
import org.lts.litematicaplus.placement.PlacementManager;
import org.lts.litematicaplus.placement.SchematicPlacement;
import org.lts.litematicaplus.util.Workers;

final class DeltaContainerResources implements ContainerHub.Connection {
    private record StorageDetails(List<DeltaApi.Material> materials, Map<String, Long> credited) {}
    private final Minecraft minecraft;
    private final UUID user;
    private final DeltaApi.Profile profile;

    private DeltaContainerResources(Minecraft minecraft, UUID user, DeltaApi.Profile profile) {
        this.minecraft = minecraft;
        this.user = user;
        this.profile = profile;
    }

    static void register() {
        ContainerHub.register(() -> {
            Minecraft minecraft = Minecraft.getInstance();
            UUID user = minecraft.getUser().getProfileId();
            DeltaApi.Profile profile = DeltaOutbox.connection(user);
            return profile == null ? null : new DeltaContainerResources(minecraft, user, profile);
        });
    }

    @Override
    public boolean active() {
        return Objects.equals(this.profile, DeltaOutbox.connection(this.user));
    }

    @Override
    public CompletableFuture<List<ContainerHub.Project>> projects(SchematicPlacement placement) {
        Path file = placement == null ? null : PlacementManager.resolve(placement.file());
        return CompletableFuture.supplyAsync(() -> {
            DeltaApi.Library library = request("list", Map.of(), DeltaApi.Library.class);
            return library.projects().stream().map(project -> new ContainerHub.Project(project.id(), project.name(),
                    DeltaSchematics.file(this.profile, project).equals(file))).toList();
        }, Workers.io());
    }

    @Override
    public CompletableFuture<ContainerHub.Resources> resources(ContainerHub.Project project, ContainerHub.Storage storage) {
        String storageId = storageId(storage);
        Map<String, Long> pending = new HashMap<>();
        Map<String, Long> pendingStorage = new HashMap<>();
        for (DeltaOutbox.Delivery row : DeltaOutbox.entries(this.user, this.profile, null)) {
            if (row.error().isEmpty()) {
                if (project.id().equals(row.project())) {
                    pending.merge(row.item(), row.amount(), Long::sum);
                }
                if (storageId.equals(row.storage())) {
                    pendingStorage.merge(row.item(), row.amount(), Long::sum);
                }
            }
        }
        return CompletableFuture.supplyAsync(() -> {
            StorageDetails details = request("storage_details", Map.of("id", project.id(), "storage", storageId),
                    StorageDetails.class);
            if (details.credited() == null) {
                throw new CompletionException(new IOException("Missing Delta storage credits"));
            }
            Map<Item, Long> result = new HashMap<>();
            Map<Item, Long> credited = new HashMap<>();
            for (DeltaApi.Material material : details.materials()) {
                long amount = material.required() - material.collected() - pending.getOrDefault(material.item(), 0L);
                Identifier id = Identifier.tryParse(material.item());
                if (amount > 0 && id != null) {
                    BuiltInRegistries.ITEM.getOptional(id).ifPresent(item -> {
                        result.put(item, amount);
                        long recorded = details.credited().getOrDefault(material.item(), 0L)
                                + pendingStorage.getOrDefault(material.item(), 0L);
                        if (recorded > 0) {
                            credited.put(item, recorded);
                        }
                    });
                }
            }
            return new ContainerHub.Resources(Map.copyOf(result), Map.copyOf(credited));
        }, Workers.io());
    }

    @Override
    public void submit(ContainerHub.Project project, ContainerHub.Storage storage, Item item, long amount, long stock,
            Consumer<Boolean> saved) {
        DeltaOutbox.enqueue(this.minecraft, this.profile, project.id(), BuiltInRegistries.ITEM.getKey(item).toString(),
                amount, storageId(storage), stock, saved);
    }

    static String storageId(ContainerHub.Storage storage) {
        BlockPos first = storage.first();
        BlockPos second = storage.second();
        if (second != null && first.compareTo(second) > 0) {
            first = storage.second();
            second = storage.first();
        }
        String key = DeltaWorld.storageWorld(storage.world()) + "\n" + storage.dimension() + "\n" + first.toShortString()
                + "\n" + (second == null ? "" : second.toShortString());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private <T> T request(String action, Map<String, ?> payload, Class<T> type) {
        try {
            return DeltaApi.request(this.profile, action, payload, type);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new CompletionException(failure);
        } catch (IOException failure) {
            throw new CompletionException(failure);
        }
    }
}
