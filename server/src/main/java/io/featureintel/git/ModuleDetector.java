package io.featureintel.git;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects code modules from a repository tree. Strategy, in order:
 * Maven modules declared in the root pom; directories that hold a build file;
 * top-level directories as a fallback. Files outside any module map to the root module ".".
 */
public final class ModuleDetector {

    public record DetectedModule(String path, String name, String kind) {
    }

    private static final Pattern MAVEN_MODULE = Pattern.compile("<module>\\s*([^<\\s]+)\\s*</module>");
    private static final Set<String> BUILD_FILES = Set.of("pom.xml", "build.gradle", "build.gradle.kts", "package.json", "go.mod", "Cargo.toml", "pyproject.toml");
    private static final Set<String> IGNORED_DIRS = Set.of("docs", "doc", "scripts", "config", ".github", ".gitlab", ".mvn", ".idea", ".vscode");

    private ModuleDetector() {
    }

    /**
     * @param files      all file paths at the scanned revision
     * @param rootPomXml content of the root pom.xml, or null
     */
    public static List<DetectedModule> detect(Collection<String> files, String rootPomXml) {
        List<DetectedModule> modules = new ArrayList<>();
        if (rootPomXml != null) {
            Matcher m = MAVEN_MODULE.matcher(rootPomXml);
            while (m.find()) {
                String path = trimSlashes(m.group(1));
                modules.add(new DetectedModule(path, lastSegment(path), "MAVEN_MODULE"));
            }
        }
        if (modules.isEmpty()) {
            Set<String> dirs = new TreeSet<>();
            for (String f : files) {
                int slash = f.lastIndexOf('/');
                if (slash > 0 && BUILD_FILES.contains(f.substring(slash + 1))) {
                    String dir = f.substring(0, slash);
                    if (dir.chars().filter(c -> c == '/').count() <= 1) {
                        dirs.add(dir);
                    }
                }
            }
            dirs.forEach(d -> modules.add(new DetectedModule(d, lastSegment(d), "BUILD_MODULE")));
        }
        if (modules.isEmpty()) {
            Set<String> top = new TreeSet<>();
            for (String f : files) {
                int slash = f.indexOf('/');
                if (slash > 0) {
                    String dir = f.substring(0, slash);
                    if (!dir.startsWith(".") && !IGNORED_DIRS.contains(dir)) {
                        top.add(dir);
                    }
                }
            }
            top.forEach(d -> modules.add(new DetectedModule(d, d, "DIRECTORY")));
        }
        modules.add(new DetectedModule(".", "(root)", "ROOT"));
        return modules;
    }

    /** Maps a file path to the module with the longest matching path prefix. */
    public static String moduleFor(String filePath, Collection<String> modulePaths) {
        String best = ".";
        for (String m : modulePaths) {
            if (!m.equals(".") && (filePath.equals(m) || filePath.startsWith(m + "/")) && m.length() > best.length()) {
                best = m;
            }
        }
        return best;
    }

    private static String trimSlashes(String s) {
        return s.replaceAll("^\\./", "").replaceAll("/+$", "");
    }

    private static String lastSegment(String path) {
        int i = path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : path;
    }
}
