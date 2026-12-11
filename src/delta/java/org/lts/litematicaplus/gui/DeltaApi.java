package org.lts.litematicaplus.gui;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import net.fabricmc.loader.api.FabricLoader;
import org.lts.litematicaplus.util.AtomicFilePersistence;

final class DeltaApi {
    static final int SCHEMATIC_LIMIT = 12 * 1024 * 1024;
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    record Profile(String url, String token) {}
    record Status(String nick, String status, String code, String token) {}
    private record Challenge(String challenge) {}

    @FunctionalInterface
    interface Proof {
        void join(String challenge) throws Exception;
    }
    record Project(String id, String name, String owner, String world, String dimension, int x, int y, int z,
            long total, long built, long revision, long required, long collected, String digest, Placement placement) {
        Placement location() {
            return this.placement == null ? new Placement(this.x, this.y, this.z, "", "") : this.placement;
        }
    }
    record Placement(int x, int y, int z, String rotation, String mirror) {
        String coordinates() {
            return this.x + " " + this.y + " " + this.z;
        }
    }
    record Library(List<Project> projects, List<String> members, boolean owner) {}
    record AccessEntry(String nick, String status, boolean owner) {}
    record AccessRoster(List<AccessEntry> entries) {}
    record Material(String item, String name, long required, long collected, String collector, long goal, long completed) {}
    record Point(String id, String name, String creator, String dimension, int x, int y, int z) {
        String coordinates() {
            return this.x + " " + this.y + " " + this.z;
        }
    }
    record Delivery(String item, String nick, long amount) {}
    record Change(String time, String actor, String action, String detail) {}
    record Details(List<Material> materials, List<Delivery> deliveries, List<Change> history, List<Point> points) {
        Details {
            points = points == null ? List.of() : points;
        }
    }
    record Acknowledgment(String id) {}
    private record Failure(String error) {}

    static final class Rejected extends IOException {
        private final String code;
        private final boolean retryable;

        Rejected(String code) {
            this(code, false);
        }

        Rejected(String code, boolean retryable) {
            super(code);
            this.code = code;
            this.retryable = retryable;
        }

        boolean retryable() {
            return this.retryable;
        }

        String code() {
            return this.code;
        }
    }

    private DeltaApi() {}

    private static Path config() {
        return FabricLoader.getInstance().getConfigDir().resolve("litematica-plus-delta.json");
    }

    static Profile load() throws IOException {
        Path file = config();
        if (!Files.isRegularFile(file)) {
            return null;
        }
        Profile existing = GSON.fromJson(Files.readString(file), Profile.class);
        if (existing == null) {
            throw new IOException("Invalid Delta profile");
        }
        return new Profile(endpoint(existing.url()).toString(), "");
    }

    static Profile configure(String url) throws IOException {
        String normalized = endpoint(url).toString();
        AtomicFilePersistence.write(config(), null, GSON.toJson(Map.of("url", normalized)));
        return new Profile(normalized, "");
    }

    static Status login(Profile profile, String nick, Proof proof) throws Exception {
        Challenge challenge = request(profile, "begin", Map.of("nick", nick), Challenge.class);
        if (challenge == null || challenge.challenge() == null || !challenge.challenge().matches("[a-f0-9]{40}")) {
            throw new IOException("Invalid Delta login challenge");
        }
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(("litematica-plus-delta/v1:" + challenge.challenge()).getBytes(StandardCharsets.US_ASCII));
        proof.join(HexFormat.of().formatHex(digest, 0, 20));
        return request(profile, "join", Map.of("nick", nick, "challenge", challenge.challenge()), Status.class);
    }

    private static URI endpoint(String value) throws Rejected {
        URI uri;
        try {
            uri = URI.create(value.endsWith("/") ? value : value + "/");
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new Rejected("invalid_url");
        }
        String host = uri.getHost();
        boolean local = host != null && List.of("localhost", "127.0.0.1", "[::1]").contains(host.toLowerCase(Locale.ROOT));
        if (host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !("https".equalsIgnoreCase(uri.getScheme()) || local && "http".equalsIgnoreCase(uri.getScheme()))) {
            throw new Rejected("invalid_url");
        }
        return uri;
    }

    static <T> T request(Profile profile, String action, Map<String, ?> payload, Class<T> type)
            throws IOException, InterruptedException {
        byte[] response = exchange(profile, action, payload, 8 * 1024 * 1024, null, () -> false);
        try {
            T value = GSON.fromJson(new String(response, StandardCharsets.UTF_8), type);
            if (value == null) {
                throw new IOException("Empty response from Delta");
            }
            return value;
        } catch (JsonParseException error) {
            throw new IOException("Invalid response from Delta", error);
        }
    }

    static byte[] download(Profile profile, String id, BiConsumer<Long, Long> progress, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        return exchange(profile, "download", Map.of("id", id), SCHEMATIC_LIMIT, progress, cancelled);
    }

    private static byte[] exchange(Profile profile, String action, Map<String, ?> payload, int limit,
            BiConsumer<Long, Long> progress, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint(profile.url()).resolve("v1/" + action))
                .timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json");
        if (!profile.token().isEmpty()) {
            builder.header("Authorization", "Bearer " + profile.token());
        }
        HttpRequest request = builder
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(payload), StandardCharsets.UTF_8)).build();
        HttpResponse<InputStream> response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
        byte[] result;
        try (InputStream body = response.body()) {
            long size = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (size > limit) {
                throw new IOException("Delta response exceeds the limit");
            }
            result = read(body, size, limit, response.statusCode() == 200 ? progress : null, cancelled);
        }
        if (response.statusCode() != 200) {
            boolean retryable = response.statusCode() >= 500 || response.statusCode() == 429;
            try {
                Failure failure = GSON.fromJson(new String(result, StandardCharsets.UTF_8), Failure.class);
                if (failure != null && failure.error() != null && failure.error().matches("[a-z_]{1,48}")) {
                    throw new Rejected(failure.error(), retryable);
                }
            } catch (JsonParseException exception) {
                if (!retryable) {
                    throw new IOException("Invalid response from Delta", exception);
                }
            }
            throw new Rejected("server_error", retryable);
        }
        return result;
    }

    private static byte[] read(InputStream body, long size, int limit, BiConsumer<Long, Long> progress,
            BooleanSupplier cancelled) throws IOException {
        long started = System.nanoTime();
        AtomicLong lastByte = new AtomicLong(started);
        AtomicBoolean finished = new AtomicBoolean();
        AtomicBoolean aborted = new AtomicBoolean();
        scheduleReadCheck(body, cancelled, started, lastByte, finished, aborted);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream(size > 0 ? (int) size : 16384);
            if (progress != null) {
                progress.accept(0L, size);
            }
            byte[] chunk = new byte[16384];
            int count;
            while ((count = body.read(chunk)) != -1) {
                if (cancelled.getAsBoolean() || aborted.get()) {
                    throw new InterruptedIOException("Delta read interrupted");
                }
                lastByte.set(System.nanoTime());
                if (count > limit - output.size()) {
                    throw new IOException("Delta response exceeds the limit");
                }
                output.write(chunk, 0, count);
                if (progress != null) {
                    progress.accept((long) output.size(), size);
                }
            }
            if (aborted.get() || cancelled.getAsBoolean() || size >= 0 && output.size() != size) {
                throw new IOException("Incomplete Delta response");
            }
            return output.toByteArray();
        } finally {
            finished.set(true);
        }
    }

    private static void scheduleReadCheck(InputStream body, BooleanSupplier cancelled, long started,
            AtomicLong lastByte, AtomicBoolean finished, AtomicBoolean aborted) {
        CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS).execute(() -> {
            if (finished.get()) {
                return;
            }
            long now = System.nanoTime();
            if (cancelled.getAsBoolean() || now - lastByte.get() >= TimeUnit.SECONDS.toNanos(30)
                    || now - started >= TimeUnit.MINUTES.toNanos(5)) {
                aborted.set(true);
                try {
                    body.close();
                } catch (IOException ignored) {
                }
            } else {
                scheduleReadCheck(body, cancelled, started, lastByte, finished, aborted);
            }
        });
    }

}
