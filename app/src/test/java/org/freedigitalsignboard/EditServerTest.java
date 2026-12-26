package org.freedigitalsignboard;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.time.LocalTime;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class EditServerTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private final AtomicLong clock = new AtomicLong(1000);
    private Inet4Address address;
    private TlsIdentity identity;
    private PlaylistStore store;

    @Before public void createStore() throws Exception {
        address = (Inet4Address) InetAddress.getByName("127.0.0.1");
        identity = TlsIdentity.create(address);
        store = new PlaylistStore(folder.getRoot().toPath());
    }

    @Test public void onlyThePairedBrowserCanPublishAndThePlaylistSurvivesRestart() throws Exception {
        try (EditServer server = open()) {
            assertEquals(401, send(server, "GET", "/api/playlist", null, null, null).status());
            assertEquals(403, send(server, "POST", "/api/pair", null, "https://example.com", pair(server)).status());

            Response paired = send(server, "POST", "/api/pair", null, server.url(), pair(server));
            assertEquals(200, paired.status());
            String token = new JSONObject(paired.body).getString("token");
            assertEquals(409, send(server, "POST", "/api/pair", null, server.url(), pair(server)).status());

            JSONObject draft = new JSONObject(send(server, "GET", "/api/playlist", token, null, null).body);
            draft.getJSONArray("slides").getJSONObject(0).put("title", "Today’s specials");
            assertEquals(200, send(server, "POST", "/api/playlist", token, server.url(), draft.toString()).status());
            assertEquals(409, send(server, "POST", "/api/playlist", token, server.url(), draft.toString()).status());
            JSONObject reopened = new JSONObject(new PlaylistStore(folder.getRoot().toPath()).snapshot());
            assertEquals("Today’s specials", reopened.getJSONArray("slides").getJSONObject(0).getString("title"));
            assertEquals(1, reopened.getInt("revision"));

            clock.addAndGet(EditServer.WINDOW_MS);
            assertFalse(server.open());
            assertThrows(java.io.IOException.class,
                    () -> send(server, "GET", "/api/playlist", token, null, null));
        }
    }

    @Test public void limitsPairingAttemptsAndRejectsUnrecognizedHosts() throws Exception {
        try (EditServer server = open()) {
            assertEquals(421, transact(server, "GET / HTTP/1.1\r\nHost: example.com\r\n\r\n", new byte[0]).status());
            assertEquals(400, transact(server, "GET / HTTP/1.1\r\nHost: " + host(server)
                    + "\r\nTransfer-Encoding: chunked\r\n\r\n", new byte[0]).status());
            for (int i = 0; i < 8; i++) {
                assertEquals(403, send(server, "POST", "/api/pair", null, server.url(), "{\"code\":\"bad\"}").status());
            }
            assertEquals(429, send(server, "POST", "/api/pair", null, server.url(), pair(server)).status());
        }
    }

    @Test public void acceptsSupportedMediaAndKeepsAssetsUsedByPublishedSlides() throws Exception {
        try (EditServer server = open()) {
            String token = new JSONObject(send(server, "POST", "/api/pair", null, server.url(), pair(server)).body)
                    .getString("token");
            byte[] png = java.util.Base64.getDecoder().decode(
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a3XcAAAAASUVORK5CYII=");
            String headers = "POST /api/assets HTTP/1.1\r\nHost: " + host(server) + "\r\nOrigin: " + server.url()
                    + "\r\nAuthorization: Bearer " + token + "\r\nX-File-Name: Cafe%20menu.png\r\nContent-Type: image/png\r\n";
            byte[] wrong = "<html>nope</html>".getBytes(StandardCharsets.UTF_8);
            assertEquals(415, transact(server, headers + "Content-Length: " + wrong.length + "\r\n\r\n", wrong).status());
            Response uploaded = transact(server, headers + "Content-Length: " + png.length + "\r\n\r\n", png);
            assertEquals(201, uploaded.status());
            String id = new JSONObject(uploaded.body).getString("id");
            JSONArray library = new JSONArray(send(server, "GET", "/api/assets", token, null, null).body);
            assertEquals("Cafe menu.png", library.getJSONObject(0).getString("name"));
            assertEquals(200, send(server, "GET", "/api/assets/" + id, token, null, null).status());

            JSONObject draft = new JSONObject(store.snapshot());
            draft.getJSONArray("slides").getJSONObject(0).put("layout", "image").put("asset", id);
            assertEquals(200, send(server, "POST", "/api/playlist", token, server.url(), draft.toString()).status());
            assertEquals(409, send(server, "DELETE", "/api/assets/" + id, token, server.url(), null).status());

            JSONObject updated = new JSONObject(store.snapshot()).put("slides", new JSONArray());
            assertEquals(200, send(server, "POST", "/api/playlist", token, server.url(), updated.toString()).status());
            assertEquals(200, send(server, "DELETE", "/api/assets/" + id, token, server.url(), null).status());
            assertNull(store.asset(id));
        }
    }

    @Test public void scheduleCanRunOvernightAndSubnetChecksUseTheActualPrefix() throws Exception {
        PlaylistStore.Slide slide = new PlaylistStore.Slide("menu", "", "Dinner", "",
                "forest", "", 10, "19:00", "02:00");
        assertTrue(slide.active(LocalTime.parse("19:00")));
        assertTrue(slide.active(LocalTime.parse("01:00")));
        assertFalse(slide.active(LocalTime.parse("02:00")));
        assertFalse(slide.active(LocalTime.parse("13:00")));
        Inet4Address local = (Inet4Address) InetAddress.getByName("192.168.5.33");
        assertTrue(EditServer.sameSubnet(InetAddress.getByName("192.168.5.63"), local, 27));
        assertFalse(EditServer.sameSubnet(InetAddress.getByName("192.168.5.64"), local, 27));
    }

    private EditServer open() throws Exception {
        return new EditServer(address, 8, 0, store, file -> InputStream.nullInputStream(),
                identity, clock::get);
    }

    private static String host(EditServer server) {
        return server.url().substring("https://".length());
    }

    private static String pair(EditServer server) throws Exception {
        return new JSONObject().put("code", server.code()).toString();
    }

    private Response send(EditServer server, String method, String path, String token, String origin, String body)
            throws Exception {
        String headers = method + " " + path + " HTTP/1.1\r\nHost: " + host(server) + "\r\n";
        if (token != null) headers += "Authorization: Bearer " + token + "\r\n";
        if (origin != null) headers += "Origin: " + origin + "\r\n";
        byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        if (body != null) headers += "Content-Type: application/json\r\nContent-Length: " + bytes.length + "\r\n";
        return transact(server, headers + "\r\n", bytes);
    }

    private Response transact(EditServer server, String headers, byte[] body) throws Exception {
        KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
        trusted.load(null, null);
        trusted.setCertificateEntry("TV", identity.certificate());
        TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trusted);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, managers.getTrustManagers(), null);
        int port = Integer.parseInt(host(server).split(":")[1]);
        try (SSLSocket client = (SSLSocket) context.getSocketFactory().createSocket(address.getHostAddress(), port)) {
            client.setSoTimeout(6000);
            javax.net.ssl.SSLParameters parameters = client.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            client.setSSLParameters(parameters);
            client.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
            client.getOutputStream().write(body);
            client.getOutputStream().flush();
            String raw = new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new Response(Integer.parseInt(raw.substring(9, 12)), raw.split("\r\n\r\n", 2)[1]);
        }
    }

    private record Response(int status, String body) {}
}
