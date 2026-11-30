package qupath.ext.cimcp;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.LoggerFactory;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;

/** Authenticated local transport between the stdio adapter and the current QuPath window. */
final class McpBridge implements AutoCloseable {
    private static final org.slf4j.Logger LOGGER = LoggerFactory.getLogger(McpBridge.class);
    private static final int MAX_FRAME = 2 * 1024 * 1024;
    private static final Gson GSON = new Gson();
    private final AtomicBoolean open = new AtomicBoolean(true);
    private final Path directory;
    private final Handler handler;
    private final ServerSocket server;
    private final FileChannel lockFile;
    private final FileLock lock;
    private final String token;
    private volatile Socket client;

    private McpBridge(Path directory, Handler handler, ServerSocket server,
                      FileChannel lockFile, FileLock lock, String token) {
        this.directory = directory;
        this.handler = handler;
        this.server = server;
        this.lockFile = lockFile;
        this.lock = lock;
        this.token = token;
    }

    static McpBridge start(Handler handler) throws IOException {
        var directory = privateDirectory();
        var lockFile = FileChannel.open(directory.resolve("session.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            FileLock lock;
            try {
                lock = lockFile.tryLock();
            } catch (OverlappingFileLockException error) {
                lock = null;
            }
            if (lock == null)
                throw new IOException("Pause Local MCP in the other QuPath window to start it here.");

            var server = new ServerSocket();
            var random = new byte[32];
            new SecureRandom().nextBytes(random);
            var bridge = new McpBridge(directory, handler, server, lockFile, lock, HexFormat.of().formatHex(random));
            try {
                server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 8);
                bridge.publish();
                Thread.ofVirtual().name("ci-analysis-mcp").start(bridge::serve);
                return bridge;
            } catch (IOException | RuntimeException error) {
                bridge.close();
                throw error;
            }
        } catch (IOException | RuntimeException error) {
            lockFile.close();
            throw error;
        }
    }

    private static Path privateDirectory() throws IOException {
        String override = System.getProperty("qupath.cimcp.directory", System.getProperty("qupath.cianalysis.mcpDirectory", ""));
        String appData = System.getenv("LOCALAPPDATA");
        Path directory;
        if (!override.isBlank())
            directory = Path.of(override);
        else if (System.getProperty("os.name").startsWith("Windows") && appData != null && !appData.isBlank())
            directory = Path.of(appData, "QuPath", "ci-analysis-mcp");
        else
            directory = Path.of(System.getProperty("user.home"), ".qupath", "ci-analysis-mcp");
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("The Local MCP session folder must be a regular directory.");
        if (Files.getFileAttributeView(directory, PosixFileAttributeView.class) != null)
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        return directory.toAbsolutePath().normalize();
    }

    Path descriptor() {
        return directory.resolve("session.json");
    }

    Path adapter() {
        return directory.resolve("ci-analysis-mcp.py");
    }

    private static String string(JsonObject request, String key) {
        var value = request.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private static void writeAtomically(Path target, FileWriter writer) throws IOException {
        var temporary = Files.createTempFile(target.getParent(), ".ci-mcp-", ".tmp");
        try {
            writer.write(temporary);
            try {
                Files.move(temporary, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @FunctionalInterface
    private interface FileWriter { void write(Path path) throws IOException; }

    private void publish() throws IOException {
        writeAtomically(adapter(), path -> {
            try (var resource = McpBridge.class.getResourceAsStream("ci-analysis-mcp.py")) {
                Files.copy(resource, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        });
        var descriptor = new JsonObject();
        descriptor.addProperty("version", 2);
        descriptor.addProperty("port", server.getLocalPort());
        descriptor.addProperty("token", token);
        writeAtomically(descriptor(), path -> Files.writeString(path, GSON.toJson(descriptor), StandardCharsets.UTF_8));
    }

    private void serve() {
        while (open.get()) {
            try (var socket = server.accept()) {
                client = socket;
                if (!open.get())
                    break;
                socket.setSoTimeout(5_000);
                var input = new DataInputStream(socket.getInputStream());
                int size = input.readInt();
                if (size < 1 || size > MAX_FRAME)
                    continue;
                byte[] frame = input.readNBytes(size);
                if (frame.length != size)
                    continue;
                var response = handle(new String(frame, StandardCharsets.UTF_8));
                byte[] bytes = GSON.toJson(response).getBytes(StandardCharsets.UTF_8);
                if (bytes.length > MAX_FRAME)
                    bytes = GSON.toJson(error("The Local MCP response is too large.")).getBytes(StandardCharsets.UTF_8);
                var output = new DataOutputStream(socket.getOutputStream());
                output.writeInt(bytes.length);
                output.write(bytes);
                output.flush();
            } catch (IOException error) {
                if (open.get())
                    LOGGER.debug("Local MCP connection ended", error);
            } finally {
                client = null;
            }
        }
    }

    private JsonObject handle(String frame) {
        try {
            var request = JsonParser.parseString(frame).getAsJsonObject();
            var supplied = string(request, "token");
            if (!MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8)))
                return error("The Local MCP session has expired.");
            var result = new JsonObject();
            result.add("result", handler.call(string(request, "tool"),
                    request.has("arguments") ? request.getAsJsonObject("arguments") : new JsonObject()));
            return result;
        } catch (IllegalArgumentException | IllegalStateException error) {
            return error(error.getMessage() == null ? "Local MCP request failed." : error.getMessage());
        } catch (Exception error) {
            LOGGER.debug("Local MCP request failed", error);
            return error("QuPath could not complete the Local MCP request.");
        }
    }

    private static JsonObject error(String detail) {
        var response = new JsonObject();
        response.addProperty("error", detail);
        return response;
    }

    @Override
    public void close() {
        if (!open.compareAndSet(true, false))
            return;
        try {
            server.close();
            var socket = client;
            if (socket != null)
                socket.close();
        } catch (IOException error) {
            LOGGER.debug("Could not close the Local MCP socket", error);
        }
        try {
            Files.deleteIfExists(descriptor());
        } catch (IOException error) {
            LOGGER.debug("Could not remove the Local MCP descriptor", error);
        }
        try (lockFile; lock) {
            // The descriptor belongs to the process holding this lock.
        } catch (IOException error) {
            LOGGER.debug("Could not release the Local MCP session lock", error);
        }
    }

    @FunctionalInterface
    interface Handler {
        com.google.gson.JsonElement call(String tool, JsonObject arguments) throws Exception;
    }
}
