package org.freedigitalsignboard;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalTime;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class PlaylistStore {
    static final int MAX_JSON = 256 * 1024;
    static final int MAX_UPLOAD = 100 * 1024 * 1024;
    private static final int MAX_ASSETS = 250;
    private static final long QUOTA = 512L * 1024 * 1024;
    private static final Pattern ASSET = Pattern.compile("[0-9a-f]{32}\\.(jpg|png|webp|mp4)");
    private static final Pattern TIME = Pattern.compile("(?:[01][0-9]|2[0-3]):[0-5][0-9]");
    private static final Set<String> LAYOUTS = Set.of("announcement", "menu", "event", "directions", "image", "video");
    private static final Set<String> THEMES = Set.of("forest", "paper", "plum", "slate");

    record Slide(String layout, String label, String title, String body, String theme,
                 String asset, int seconds, String start, String end) {
        boolean active(LocalTime now) {
            if (start.isEmpty() || start.equals(end)) return true;
            LocalTime from = LocalTime.parse(start);
            LocalTime until = LocalTime.parse(end);
            if (from.isBefore(until)) return !now.isBefore(from) && now.isBefore(until);
            return !now.isBefore(from) || now.isBefore(until);
        }
    }

    static final class Rejected extends Exception {
        final int status;
        Rejected(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private final Path root;
    private final Path library;
    private final Path playlist;
    private JSONObject current;
    private final ReentrantLock uploadLock = new ReentrantLock();

    PlaylistStore(Path root) throws IOException, JSONException {
        this.root = root;
        library = Files.createDirectories(root.resolve("media"));
        playlist = root.resolve("playlist.json");
        if (Files.exists(playlist)) {
            current = new JSONObject(new String(Files.readAllBytes(playlist), StandardCharsets.UTF_8));
        } else {
            JSONObject welcome = new JSONObject()
                    .put("layout", "announcement").put("label", "FREE DIGITAL SIGNBOARD")
                    .put("title", "Make this screen yours.")
                    .put("body", "Press OK on the remote to open editing.")
                    .put("theme", "forest").put("asset", "").put("seconds", 10)
                    .put("start", "").put("end", "");
            current = new JSONObject().put("revision", 0).put("slides", new JSONArray().put(welcome));
        }
        Files.deleteIfExists(root.resolve("playlist.tmp"));
        Files.deleteIfExists(library.resolve("upload.tmp"));
    }

    synchronized String snapshot() {
        return current.toString();
    }

    synchronized JSONArray assetList() throws IOException, JSONException {
        JSONArray list = new JSONArray();
        try (Stream<Path> paths = Files.list(library)) {
            for (Path file : paths.filter(path -> validId(path.getFileName().toString()))
                    .sorted().collect(Collectors.toList())) {
                String id = file.getFileName().toString();
                Path metadata = library.resolve(id + ".name");
                String name = Files.exists(metadata)
                        ? new String(Files.readAllBytes(metadata), StandardCharsets.UTF_8) : id;
                list.put(new JSONObject().put("id", id).put("name", name).put("bytes", Files.size(file)));
            }
        }
        return list;
    }

    synchronized String publish(String input, BooleanSupplier authorized)
            throws JSONException, IOException, Rejected {
        JSONObject data = new JSONObject(input);
        if (data.getLong("revision") != current.getLong("revision")) {
            throw new Rejected(409, "The TV playlist has changed. Reload it before publishing.");
        }
        JSONArray slides = data.getJSONArray("slides");
        if (slides.length() > 50) throw new Rejected(400, "A playlist can hold up to 50 slides.");
        JSONArray normalized = new JSONArray();
        for (int i = 0; i < slides.length(); i++) {
            Slide slide = parseSlide(slides.getJSONObject(i));
            if (!LAYOUTS.contains(slide.layout) || !THEMES.contains(slide.theme)
                    || slide.title.length() > 72 || slide.label.length() > 32 || slide.body.length() > 400
                    || slide.seconds < 3 || slide.seconds > 600 || !validSchedule(slide)
                    || slide.body.split("\n", -1).length > 8) {
                throw new Rejected(400, "Slide " + (i + 1) + " has invalid text, timing, or layout.");
            }
            if (slide.layout.equals("image") || slide.layout.equals("video")) {
                Path file = asset(slide.asset);
                if (file == null || slide.layout.equals("video") != slide.asset.endsWith(".mp4")) {
                    throw new Rejected(400, "Choose a matching media file for slide " + (i + 1) + ".");
                }
            } else if (slide.title.trim().isEmpty() || !slide.asset.isEmpty()) {
                throw new Rejected(400, "Give slide " + (i + 1) + " a title.");
            }
            normalized.put(new JSONObject()
                    .put("layout", slide.layout).put("label", slide.label).put("title", slide.title)
                    .put("body", slide.body).put("theme", slide.theme).put("asset", slide.asset)
                    .put("seconds", slide.seconds).put("start", slide.start).put("end", slide.end));
        }
        JSONObject updated = new JSONObject().put("revision", current.getLong("revision") + 1)
                .put("slides", normalized);
        Path temporary = root.resolve("playlist.tmp");
        try {
            if (!authorized.getAsBoolean()) throw new Rejected(401, "Editing session has ended.");
            try (java.io.FileOutputStream output = new FileOutputStream(temporary.toFile())) {
                output.write(updated.toString().getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            Files.move(temporary, playlist, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            current = updated;
            return current.toString();
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static Slide parseSlide(JSONObject slide) throws JSONException {
        Object seconds = slide.get("seconds");
        if (!(seconds instanceof Integer) && !(seconds instanceof Long)) {
            throw new JSONException("Slide duration must be an integer.");
        }
        long duration = ((Number) seconds).longValue();
        if (duration < 3 || duration > 600) throw new JSONException("Slide duration is out of range.");
        return new Slide(slide.getString("layout"), slide.getString("label"), slide.getString("title"),
                slide.getString("body"), slide.getString("theme"), slide.getString("asset"),
                (int) duration, slide.getString("start"), slide.getString("end"));
    }

    private static boolean validSchedule(Slide slide) {
        return (slide.start.isEmpty() && slide.end.isEmpty())
                || (TIME.matcher(slide.start).matches() && TIME.matcher(slide.end).matches());
    }

    static boolean validId(String id) {
        return id != null && ASSET.matcher(id).matches();
    }

    Path asset(String id) {
        if (!validId(id)) return null;
        Path path = library.resolve(id);
        return Files.isRegularFile(path) ? path : null;
    }

    String upload(InputStream input, int length, String type, String name, BooleanSupplier authorized)
            throws IOException, Rejected {
        if (!uploadLock.tryLock()) throw new Rejected(409, "Another file is uploading. Try again shortly.");
        try {
            return writeUpload(input, length, type, name, authorized);
        } finally {
            uploadLock.unlock();
        }
    }

    private String writeUpload(InputStream input, int length, String type, String name, BooleanSupplier authorized)
            throws IOException, Rejected {
        if (length < 12 || length > MAX_UPLOAD) throw new Rejected(413, "Use a file between 12 bytes and 100 MiB.");
        String extension = switch (type) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            case "video/mp4" -> "mp4";
            default -> throw new Rejected(415, "Use a JPEG, PNG, WebP, or MP4 file.");
        };
        long occupied = 0;
        try (Stream<Path> paths = Files.list(library)) {
            java.util.List<Path> media = paths.filter(file -> validId(file.getFileName().toString()))
                    .limit(MAX_ASSETS).collect(Collectors.toList());
            if (media.size() >= MAX_ASSETS) {
                throw new Rejected(507, "The library can hold up to 250 files. Remove files you no longer use.");
            }
            for (Path path : media) occupied += Files.size(path);
        }
        if (occupied + length > QUOTA || library.toFile().getUsableSpace() < length + 32L * 1024 * 1024) {
            throw new Rejected(507, "Media storage is full. Remove files you no longer use.");
        }

        byte[] signature = new byte[12];
        new DataInputStream(input).readFully(signature);
        if (!hasSignature(signature, extension)) {
            throw new Rejected(415, "The file contents do not match the selected format.");
        }
        String id = UUID.randomUUID().toString().replace("-", "") + "." + extension;
        Path staging = library.resolve("upload.tmp");
        Path metadata = library.resolve(id + ".name");
        boolean moved = false;
        try {
            try (FileOutputStream output = new FileOutputStream(staging.toFile())) {
                output.write(signature);
                byte[] buffer = new byte[32 * 1024];
                int remaining = length - signature.length;
                while (remaining > 0) {
                    int count = input.read(buffer, 0, Math.min(remaining, buffer.length));
                    if (count < 0) throw new IOException("Incomplete upload");
                    output.write(buffer, 0, count);
                    remaining -= count;
                }
                output.getFD().sync();
            }
            if (!authorized.getAsBoolean()) throw new Rejected(401, "Editing session has ended.");
            String display = name.replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
            if (!display.isEmpty()) {
                int end = display.offsetByCodePoints(0, Math.min(90, display.codePointCount(0, display.length())));
                Files.write(metadata, display.substring(0, end).getBytes(StandardCharsets.UTF_8));
            }
            Files.move(staging, library.resolve(id), StandardCopyOption.ATOMIC_MOVE);
            moved = true;
            return id;
        } finally {
            Files.deleteIfExists(staging);
            if (!moved) Files.deleteIfExists(metadata);
        }
    }

    synchronized void remove(String id, BooleanSupplier authorized) throws Rejected, JSONException, IOException {
        Path file = asset(id);
        if (file == null) throw new Rejected(404, "Media file was not found.");
        JSONArray slides = current.getJSONArray("slides");
        for (int i = 0; i < slides.length(); i++) {
            if (slides.getJSONObject(i).getString("asset").equals(id)) {
                throw new Rejected(409, "Publish a playlist without this media before removing it.");
            }
        }
        if (!authorized.getAsBoolean()) throw new Rejected(401, "Editing session has ended.");
        Files.delete(file);
        Files.deleteIfExists(library.resolve(id + ".name"));
    }

    static String mediaType(String id) {
        if (id.endsWith(".jpg")) return "image/jpeg";
        if (id.endsWith(".png")) return "image/png";
        if (id.endsWith(".webp")) return "image/webp";
        return "video/mp4";
    }

    private static boolean hasSignature(byte[] bytes, String extension) {
        String ascii = new String(bytes, StandardCharsets.ISO_8859_1);
        return switch (extension) {
            case "jpg" -> (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255;
            case "png" -> ascii.startsWith("\u0089PNG\r\n\u001a\n");
            case "webp" -> ascii.startsWith("RIFF") && ascii.endsWith("WEBP");
            case "mp4" -> ascii.substring(4, 8).equals("ftyp");
            default -> false;
        };
    }
}
