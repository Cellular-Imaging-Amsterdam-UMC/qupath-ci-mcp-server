package qupath.ext.cimcp;

import com.google.gson.*;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.VBox;
import qupath.lib.common.Version;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.extensions.QuPathExtension;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiFunction;

public final class CIMcpServer implements QuPathExtension {
    private record Provider(JsonArray tools, BiFunction<String, JsonObject, JsonElement> handler) {}
    private static final Map<String, Provider> PROVIDERS = new LinkedHashMap<>();
    private static QuPathGUI gui;
    private static McpBridge bridge;
    private static boolean requested;
    private static boolean paused;
    private static String issue;
    private static Dialog<Void> window;
    private static final javafx.beans.property.ReadOnlyStringWrapper status =
            new javafx.beans.property.ReadOnlyStringWrapper("Open a local QuPath project.");
    private static final javafx.beans.property.ReadOnlyStringWrapper activity =
            new javafx.beans.property.ReadOnlyStringWrapper("");

    public static javafx.beans.property.ReadOnlyStringProperty statusProperty() { return status.getReadOnlyProperty(); }

    public static void log(String text) {
        Runnable append = () -> {
            var value = activity.get() + java.time.LocalTime.now().withNano(0) + "  "
                    + text.replace('\n', ' ').replace('\r', ' ') + "\n";
            activity.set(value.length() <= 32_000 ? value : value.substring(value.indexOf('\n', value.length()-30_000)+1));
        };
        if (Platform.isFxApplicationThread()) append.run(); else Platform.runLater(append);
    }

    private static void updateStatus() {
        status.set(bridge != null ? "Running on localhost · " + gui.getProject().getName()
                : issue != null ? issue : gui == null || gui.getProject() == null ? "Open a local QuPath project." : "Local MCP is paused.");
    }

    @Override public void installExtension(QuPathGUI qupath) {
        gui = qupath;
        var menu = qupath.getMenu("Extensions>CI MCP Server", true);
        var icon = new Label("↔");
        icon.setStyle("-fx-background-color: #176d64; -fx-text-fill: white; -fx-font-weight: bold; -fx-padding: 1 4; -fx-background-radius: 3;");
        menu.setGraphic(icon);
        var action = CiUi.item("Local MCP…");
        action.setOnAction(event -> show(qupath));
        menu.getItems().add(action);
        qupath.projectProperty().addListener((obs, previous, current) -> {
            stop();
            if (requested) start(qupath);
        });
        qupath.getStage().addEventHandler(javafx.stage.WindowEvent.WINDOW_HIDDEN, event -> stop());
        CiGuide.install(qupath, menu);
    }

    public static synchronized AutoCloseable register(String id, JsonArray tools,
                                                       BiFunction<String, JsonObject, JsonElement> handler) {
        var provider = new Provider(tools.deepCopy(), handler);
        PROVIDERS.put(id, provider);
        return () -> unregister(id, provider);
    }

    private static synchronized void unregister(String id, Provider provider) { PROVIDERS.remove(id, provider); }

    private static JsonElement dispatch(String tool, JsonObject args, Object project) {
        if (gui == null || gui.getProject() != project)
            throw new IllegalStateException("The active QuPath project changed. Reconnect.");
        Provider provider = null;
        synchronized (CIMcpServer.class) {
            if ("_list_tools".equals(tool)) {
                var tools = Skills.tools();
                PROVIDERS.values().forEach(value -> tools.addAll(value.tools()));
                return tools;
            }
            if (Skills.handles(tool)) return Skills.call(tool, args);
            if ("propose_script".equals(tool)) tool = "write_script";
            for (var candidate : PROVIDERS.values()) {
                for (var spec : candidate.tools()) {
                    if (tool.equals(spec.getAsJsonObject().get("name").getAsString()))
                        provider = candidate;
                }
            }
        }
        if (provider == null) throw new IllegalArgumentException("Open the corresponding CI extension to use this tool.");
        var result = provider.handler().apply(tool, args);
        log(tool + " · completed");
        return result;
    }

    public static synchronized void start(QuPathGUI qupath) {
        if (paused) return;
        requested = true;
        issue = null;
        var project = qupath.getProject();
        if (bridge != null || project == null || project.getPath() == null) {
            updateStatus();
            return;
        }
        try {
            bridge = McpBridge.start((tool, args) -> dispatch(tool, args, project));
            log("Local MCP started for " + project.getName());
        } catch (IOException | RuntimeException e) {
            issue = e.getMessage();
        }
        updateStatus();
    }

    private static synchronized void stop() {
        if (bridge == null) return;
        bridge.close();
        bridge = null;
        updateStatus();
    }

    public static synchronized Path adapter() { return bridge == null ? null : bridge.adapter(); }
    public static synchronized Path descriptor() { return bridge == null ? null : bridge.descriptor(); }

    public static void show(QuPathGUI qupath) {
        if (!Platform.isFxApplicationThread()) {
            Platform.runLater(() -> show(qupath));
            return;
        }
        if (!requested && !paused && bridge == null) start(qupath);
        if (window != null) {
            window.getDialogPane().getScene().getWindow().requestFocus();
            return;
        }
        var dialog = CiUi.<Void>dialog();
        window = dialog;
        dialog.initModality(javafx.stage.Modality.NONE);
        dialog.initOwner(qupath.getStage());
        dialog.setTitle("CI MCP Server");
        var heading = new Label("CI MCP Server");
        heading.setStyle("-fx-text-fill: #52ac94; -fx-font-weight: bold; -fx-font-size: 18px;");
        var label = new Label();
        label.textProperty().bind(status);
        label.setWrapText(true);
        var command = new TextField();
        command.setEditable(false);
        command.setPrefWidth(570);
        var copy = CiUi.button("Copy Codex command");
        var toggle = new Button();
        toggle.setId("analysis-mcp-toggle");
        Runnable update = () -> {
            var adapter = adapter();
            var session = descriptor();

            String python = System.getenv("QUPATH_FULL_PYTHON");
            command.setText(adapter == null ? "" : "codex mcp add qupath-ci -- " +
                    quote(python == null ? "python" : python) + " -u " + quote(adapter.toString()) +
                    " --session " + quote(session.toString()));
            copy.setDisable(adapter == null);
            toggle.setText(adapter == null ? "Start" : "Pause");
            toggle.setGraphic(null);
            CiUi.decorate(toggle);
        };
        toggle.setOnAction(e -> {
            if (adapter() == null) {
                paused = false;
                start(qupath);
            } else {
                paused = true;
                requested = false;
                stop();
            }
            update.run();
        });
        copy.setOnAction(e -> {
            var content = new ClipboardContent();
            content.putString(command.getText());
            Clipboard.getSystemClipboard().setContent(content);
        });
        var buttons = new javafx.scene.layout.HBox(8, copy, toggle);
        var log = new TextArea();
        log.setId("analysis-mcp-log");
        log.setEditable(false);
        log.setPrefRowCount(6);
        log.textProperty().bind(activity);
        dialog.getDialogPane().setContent(new VBox(10, new javafx.scene.layout.HBox(10, heading, CiGuide.help()), label, command, buttons, log));
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        var listener = (javafx.beans.InvalidationListener) ignored -> update.run();
        status.addListener(listener);
        dialog.setOnHidden(e -> {
            status.removeListener(listener);
            window = null;
        });
        update.run();
        dialog.show();
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    @Override public String getName() { return "CI MCP Server"; }
    @Override public String getDescription() { return "Authenticated local MCP tools for the current QuPath project."; }
    @Override public Version getQuPathVersion() { return Version.parse("0.7.0"); }
}
