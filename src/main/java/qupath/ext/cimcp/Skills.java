package qupath.ext.cimcp;

import com.google.gson.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

final class Skills {
    private static final List<String> IDS = List.of("workflow", "analysis", "drift-correction", "denoise", "deconvolve", "dl-segmentation",
            "spectral-unmixing", "pixel-classifier", "object-classifier", "hcs-ome-zarr", "confluence", "trackastra",
            "tools", "omero", "groovy", "mcp-server").stream().map(id -> "qupath-ci-" + id).toList();

    static boolean handles(String tool) { return "ci_list_skills".equals(tool) || "ci_read_skill".equals(tool); }

    static JsonArray tools() {
        return JsonParser.parseString("""
            [
              {"name":"ci_list_skills","description":"List the installed QuPath CI extension skills.",
               "inputSchema":{"type":"object","properties":{},"additionalProperties":false},
               "annotations":{"readOnlyHint":true,"openWorldHint":false}},
              {"name":"ci_read_skill","description":"Read the workflow and MCP instructions for one installed CI extension.",
               "inputSchema":{"type":"object","properties":{"name":{"type":"string"}},"required":["name"],"additionalProperties":false},
               "annotations":{"readOnlyHint":true,"openWorldHint":false}}
            ]
            """).getAsJsonArray();
    }

    static JsonElement call(String tool, JsonObject args) {
        if ("ci_read_skill".equals(tool)) {
            var name = args.get("name");
            if (name == null || !name.isJsonPrimitive() || !IDS.contains(name.getAsString()))
                throw new IllegalArgumentException("Choose an installed skill from ci_list_skills.");
            return read(name.getAsString(), true);
        }
        var available = new JsonArray();
        for (var name : IDS) {
            var skill = read(name, false);
            if (skill != null) available.add(skill);
        }
        return available;
    }

    private static JsonObject read(String name, boolean required) {
        var resource = "/META-INF/qupath-ci/skills/" + name + "/SKILL.md";
        try (var stream = Skills.class.getResourceAsStream(resource)) {
            if (stream == null) {
                if (required) throw new IllegalArgumentException("The chosen CI extension skill is not installed.");
                return null;
            }
            var content = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            var result = new JsonObject();
            result.addProperty("name", name);
            result.addProperty("uri", "qupath-ci-skill://" + name + "/SKILL.md");
            result.addProperty("description", content.lines().filter(line -> line.startsWith("description: "))
                    .findFirst().map(line -> line.substring(13)).orElse(""));
            if (required) result.addProperty("content", content);
            return result;
        } catch (IOException error) {
            throw new IllegalStateException("Could not read the installed CI skill.", error);
        }
    }
}
