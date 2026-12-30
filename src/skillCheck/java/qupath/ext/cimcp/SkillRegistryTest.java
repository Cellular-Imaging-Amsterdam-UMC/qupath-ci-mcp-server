package qupath.ext.cimcp;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Check the registry against a set of built extensions without starting a project. */
public class SkillRegistryTest {
    public static void main(String[] args) throws IOException {
        var path = Pattern.compile("META-INF/qupath-ci/skills/(qupath-ci-[a-z0-9-]+)/SKILL[.]md");
        var expected = new TreeMap<String,String>();
        try (var files = Files.newDirectoryStream(Path.of(args[0]), "qupath-ci-*.jar")) {
            for (var file : files) {
                try (var jar = new JarFile(file.toFile())) {
                    for (var entry : jar.stream().toList()) {
                        var match = path.matcher(entry.getName());
                        if (!match.matches()) continue;
                        try (var in = jar.getInputStream(entry)) {
                            var text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                            if (expected.put(match.group(1), text) != null)
                                throw new AssertionError("Duplicate skill in " + file);
                        }
                    }
                }
            }
        }
        // The server under test supplies its own skill, even without other extensions.
        expected.remove("qupath-ci-mcp-server");
        boolean server = false;
        int count = 0;
        for (var skill : Skills.call("ci_list_skills", new JsonObject()).getAsJsonArray()) {
            var name = skill.getAsJsonObject().get("name").getAsString();
            var query = new JsonObject();
            query.addProperty("name", name);
            var text = Skills.call("ci_read_skill", query).getAsJsonObject().get("content").getAsString();
            if (!text.lines().anyMatch(line -> line.equals("name: " + name)))
                throw new AssertionError("Skill name mismatch for " + name);
            if (name.equals("qupath-ci-mcp-server")) server = true;
            else if (!text.equals(expected.remove(name))) throw new AssertionError("Unexpected content for " + name);
            count++;
        }
        if (!server || !expected.isEmpty()) throw new AssertionError("Missing skills " + expected.keySet());
        System.out.println("Verified " + count + " installed skills");
    }
}
