package io.featureintel.git;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds HTTP endpoints declared in source code, so "谁负责 POST /api/fx/quotes" can be answered from the controller that
 * serves it. Reads Spring MVC / WebFlux mapping annotations and JAX-RS {@code @Path}; a class-level mapping is used as
 * the prefix of the method-level ones. Text-based and forgiving: it never fails on code it does not understand.
 */
public final class EndpointExtractor {

    /** One declared endpoint. {@code method} is GET, POST, ... or ANY when the mapping does not restrict it. */
    public record Endpoint(String method, String path, String file, int line) {
    }

    private static final Pattern MAPPING = Pattern.compile(
            "@(Get|Post|Put|Delete|Patch|Request)Mapping\\s*(\\(([^)]*)\\))?");
    private static final Pattern JAXRS_PATH = Pattern.compile("@Path\\s*\\(\\s*\"([^\"]*)\"\\s*\\)");
    private static final Pattern JAXRS_METHOD = Pattern.compile("@(GET|POST|PUT|DELETE|PATCH)\\b");
    private static final Pattern FIRST_STRING = Pattern.compile("\"([^\"]*)\"");
    private static final Pattern REQUEST_METHOD = Pattern.compile("RequestMethod\\.(GET|POST|PUT|DELETE|PATCH)");
    private static final Pattern TYPE_DECLARATION = Pattern.compile("\\b(class|interface|object)\\s+\\w+");

    private EndpointExtractor() {
    }

    public static boolean isCandidate(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return (lower.endsWith(".java") || lower.endsWith(".kt")) && !lower.contains("/test/");
    }

    public static List<Endpoint> extract(String file, String source) {
        if (!source.contains("Mapping") && !source.contains("@Path")) {
            return List.of();
        }
        String[] lines = source.split("\n", -1);
        // The first type declaration splits class-level annotations from method-level ones.
        int typeLine = lines.length;
        for (int i = 0; i < lines.length; i++) {
            if (TYPE_DECLARATION.matcher(lines[i]).find() && !lines[i].trim().startsWith("//") && !lines[i].trim().startsWith("*")) {
                typeLine = i;
                break;
            }
        }
        String prefix = "";
        List<Endpoint> result = new ArrayList<>();
        String pendingJaxrsMethod = null;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) {
                continue;
            }
            Matcher m = MAPPING.matcher(line);
            while (m.find()) {
                String kind = m.group(1);
                String args = m.group(3) == null ? "" : m.group(3);
                List<String> paths = paths(args);
                if (i < typeLine) {
                    prefix = paths.isEmpty() ? "" : paths.getFirst();
                    continue;
                }
                String method = kind.equals("Request") ? requestMethod(args) : kind.toUpperCase(Locale.ROOT);
                for (String p : paths.isEmpty() ? List.of("") : paths) {
                    result.add(new Endpoint(method, join(prefix, p), file, i + 1));
                }
            }
            Matcher jm = JAXRS_METHOD.matcher(line);
            if (jm.find() && i >= typeLine) {
                pendingJaxrsMethod = jm.group(1);
            }
            Matcher jp = JAXRS_PATH.matcher(line);
            if (jp.find()) {
                if (i < typeLine) {
                    prefix = jp.group(1);
                } else {
                    result.add(new Endpoint(pendingJaxrsMethod == null ? "ANY" : pendingJaxrsMethod, join(prefix, jp.group(1)), file, i + 1));
                    pendingJaxrsMethod = null;
                }
            } else if (pendingJaxrsMethod != null && trimmed.matches("(public|protected|private|fun|suspend).*\\(.*")) {
                result.add(new Endpoint(pendingJaxrsMethod, join(prefix, ""), file, i + 1));
                pendingJaxrsMethod = null;
            }
        }
        return result;
    }

    private static List<String> paths(String args) {
        List<String> result = new ArrayList<>();
        String scope = args;
        // value = {...} or path = {...}; otherwise the first string literal is the path.
        Matcher named = Pattern.compile("(?:value|path)\\s*=\\s*(\\{[^}]*}|\"[^\"]*\")").matcher(args);
        if (named.find()) {
            scope = named.group(1);
        } else if (args.contains("=") && !args.trim().startsWith("\"") && !args.trim().startsWith("{")) {
            return result;
        }
        Matcher s = FIRST_STRING.matcher(scope);
        while (s.find()) {
            result.add(s.group(1));
            if (!scope.trim().startsWith("{")) {
                break;
            }
        }
        return result;
    }

    private static String requestMethod(String args) {
        Matcher m = REQUEST_METHOD.matcher(args);
        return m.find() ? m.group(1) : "ANY";
    }

    static String join(String prefix, String path) {
        String joined = ("/" + prefix + "/" + path).replaceAll("/+", "/");
        return joined.length() > 1 && joined.endsWith("/") ? joined.substring(0, joined.length() - 1) : joined;
    }

    /**
     * True when a concrete request path such as {@code /api/fx/quotes/42} fits a declared one such as
     * {@code /api/fx/quotes/{id}}. Query strings, a host and a trailing slash are ignored; {@code *} matches one segment.
     */
    public static boolean matches(String declared, String requested) {
        String[] d = normalise(declared).split("/");
        String[] r = normalise(requested).split("/");
        if (d.length != r.length) {
            return false;
        }
        for (int i = 0; i < d.length; i++) {
            boolean variable = (d[i].startsWith("{") && d[i].endsWith("}")) || d[i].equals("*")
                    || (r[i].startsWith("{") && r[i].endsWith("}")) || r[i].startsWith(":");
            if (!variable && !d[i].equalsIgnoreCase(r[i])) {
                return false;
            }
        }
        return true;
    }

    public static String normalise(String path) {
        String p = path.replaceFirst("^[a-zA-Z]+://[^/]+", "");
        int q = p.indexOf('?');
        if (q >= 0) {
            p = p.substring(0, q);
        }
        int h = p.indexOf('#');
        if (h >= 0) {
            p = p.substring(0, h);
        }
        return join("", p);
    }
}
