package org.lts.litematicaplus.gui;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import com.mojang.authlib.exceptions.AuthenticationException;
import com.mojang.authlib.minecraft.SessionService;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

final class DeltaMojangAuth {
    private static final String HOST = "sessionserver.mojang.com";
    private static final URI RESOLVER = URI.create("https://8.8.8.8/resolve?name=" + HOST + "&type=A");
    private static final int TIMEOUT = 4000;
    private static final Gson GSON = new Gson();
    private static final HttpClient DNS = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(TIMEOUT))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    private record Answer(int type, String data) {}
    private record DnsResponse(@SerializedName("Answer") List<Answer> answers) {}

    private DeltaMojangAuth() {}

    static void join(SessionService sessions, UUID account, String token, String proof)
            throws IOException, InterruptedException {
        try {
            sessions.joinServer(account, token, proof);
        } catch (AuthenticationException exception) {
            joinWithPublicDns(account, token, proof);
        }
    }

    static void joinWithPublicDns(UUID account, String token, String proof) throws IOException, InterruptedException {
        try {
            HttpRequest query = HttpRequest.newBuilder(RESOLVER).timeout(Duration.ofMillis(TIMEOUT))
                    .header("Accept", "application/dns-json").build();
            HttpResponse<String> reply = DNS.send(query, HttpResponse.BodyHandlers.ofString());
            if (reply.statusCode() != 200) {
                throw new IOException("DNS returned HTTP " + reply.statusCode());
            }
            DnsResponse response = GSON.fromJson(reply.body(), DnsResponse.class);
            List<String> addresses = response.answers().stream()
                    .filter(answer -> answer.type() == 1 && answer.data() != null)
                    .map(Answer::data).distinct().limit(2).toList();
            byte[] body = GSON.toJson(Map.of("accessToken", token,
                    "selectedProfile", account.toString().replace("-", ""), "serverId", proof))
                    .getBytes(StandardCharsets.UTF_8);
            for (String address : addresses) {
                int code;
                try {
                    code = post(InetAddress.ofLiteral(address), body);
                } catch (IOException | IllegalArgumentException unreachable) {
                    continue;
                }
                if (code == 204) {
                    return;
                }
                if (code == 401 || code == 403) {
                    throw new DeltaApi.Rejected("minecraft_session");
                }
            }
        } catch (DeltaApi.Rejected error) {
            throw error;
        } catch (IOException | RuntimeException unavailable) {
            throw new DeltaApi.Rejected("minecraft_transport");
        }
        throw new DeltaApi.Rejected("minecraft_transport");
    }

    private static int post(InetAddress address, byte[] body) throws IOException {
        SSLSocketFactory tls = (SSLSocketFactory) SSLSocketFactory.getDefault();
        try (Socket tcp = new Socket()) {
            tcp.connect(new InetSocketAddress(address, 443), TIMEOUT);
            tcp.setSoTimeout(TIMEOUT);
            try (SSLSocket socket = (SSLSocket) tls.createSocket(tcp, HOST, 443, true)) {
                var settings = socket.getSSLParameters();
                settings.setEndpointIdentificationAlgorithm("HTTPS");
                settings.setServerNames(List.of(new SNIHostName(HOST)));
                socket.setSSLParameters(settings);
                socket.startHandshake();
                String headers = "POST /session/minecraft/join HTTP/1.1\r\nHost: " + HOST
                        + "\r\nContent-Type: application/json\r\nContent-Length: " + body.length
                        + "\r\nConnection: close\r\n\r\n";
                var output = socket.getOutputStream();
                output.write(headers.getBytes(StandardCharsets.US_ASCII));
                output.write(body);
                output.flush();
                var input = new BufferedInputStream(socket.getInputStream());
                byte[] status = input.readNBytes(12);
                String prefix = new String(status, StandardCharsets.US_ASCII);
                if (!prefix.matches("HTTP/1\\.[01] [0-9]{3}")) {
                    throw new IOException("Unexpected response from Mojang");
                }
                return Integer.parseInt(prefix.substring(9));
            }
        }
    }
}
