import com.fasterxml.jackson.core.*;
import java.io.IOException;
import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.errors.*;
import static org.apache.kafka.common.acl.AclOperation.*;

/** M2-48a, INT-U01–U03. Only health GETs and Kafka metadata requests. */
class Machine4Check {
    static final String HOST = "machine4";
    static final String ADMIN = "Team 14 operator / nobi098";
    static final String PP = "Khoa (PP deployment)";
    static final String TESTER = "you: turn on Tailscale on this computer";
    static final int TIMEOUT = 4000;
    static final Map<String, Set<AclOperation>> TOPICS = new LinkedHashMap<>();
    static {
        // Customer-Portal/deploy/machine4/kafka/provision.sh, seen at 3c5ab6e.
        for (String name : List.of("rs.pp.search", "rs.pp.rooms", "rs.pp.booking", "rs.cp.event.favorite")) {
            TOPICS.put(name + ".request", Set.of(READ));
            TOPICS.put(name + ".response", Set.of(WRITE));
        }
        for (String name : List.of("rs.cp.rating", "rs.cp.customer")) {
            TOPICS.put(name + ".request", Set.of(WRITE));
            TOPICS.put(name + ".response", Set.of(READ));
        }
        TOPICS.put("rs.pp.booking.outcome", Set.of(WRITE));
        TOPICS.put("rs.cp.payment.command.request", Set.of(WRITE));
        TOPICS.put("rs.pp.payment.command.response", Set.of(READ));
        TOPICS.put("rs.pp.payment.command.result", Set.of(READ));
        // Both endpoints of these internal flows run as pp.
        for (String name : List.of("pp.room.events", "pp.discount.request", "pp.discount.response",
                "pp.search.top.request", "pp.search.top.response",
                "pp.booking.check.request", "pp.booking.check.response", "pp.rating.events",
                "pp.profile.events"))
            TOPICS.put(name, Set.of(READ, WRITE));
    }

    int blockers;
    void report(boolean ok, String check, String owner) {
        if (!ok) blockers++;
        System.out.println(ok ? "PASS     " + check : "BLOCKED  " + check + " — " + owner);
    }

    /** The output of a tailscale command, or null when it fails or takes too long. */
    static String tailscale(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("tailscale"));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (!p.waitFor(TIMEOUT, TimeUnit.MILLISECONDS)) {
            p.destroyForcibly();
            return null;
        }
        return p.exitValue() == 0 ? new String(p.getInputStream().readAllBytes()).strip() : null;
    }

    /** "status" fails while Tailscale is off or logged out, although "ip" still answers from its cache. */
    static boolean tailscaleOn() {
        try { return tailscale("status", "--peers=false") != null; } catch (Exception notInstalled) { return false; }
    }

    static boolean tailnet() throws Exception {
        String ip = tailscale("ip", "-4", HOST);
        if (ip == null || !ip.matches("100\\.\\d+\\.\\d+\\.\\d+")) return false;
        int second = Integer.parseInt(ip.split("\\.")[1]);
        if (second < 64 || second > 127) return false;
        return Arrays.stream(InetAddress.getAllByName(HOST))
                .filter(a -> a instanceof Inet4Address).map(InetAddress::getHostAddress)
                .distinct().toList().equals(List.of(ip));
    }

    static boolean up(int code, String body) {
        if (code != 200) return false;
        try (JsonParser parser = new JsonFactory().createParser(body)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) return false;
            boolean healthy = false;
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String key = parser.currentName();
                parser.nextToken();
                if ("status".equals(key)) healthy = "UP".equals(parser.getValueAsString());
                parser.skipChildren();
            }
            return healthy && parser.currentToken() == JsonToken.END_OBJECT && parser.nextToken() == null;
        } catch (IOException malformed) {
            return false;
        }
    }

    void health(String service, int port) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) URI.create("http://" + HOST + ":" + port + "/actuator/health")
                    .toURL().openConnection(Proxy.NO_PROXY);
            c.setConnectTimeout(TIMEOUT);
            c.setReadTimeout(TIMEOUT);
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            String body = "";
            if (code == 200) {
                try (var in = c.getInputStream()) { body = new String(in.readNBytes(8192)); }
            }
            boolean ok = up(code, body);
            report(ok, service + " HTTP " + code + (ok ? " UP" : " (health unconfirmed)"), PP);
        } catch (IOException e) {
            report(false, service + (e instanceof ConnectException ? " connection refused" :
                    " unreachable (" + e.getClass().getSimpleName() + ")"), PP + " / " + ADMIN);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String password(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return "";
        var permissions = Files.getPosixFilePermissions(path);
        if (!Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
                .containsAll(permissions)) return "";
        for (String line : Files.readAllLines(path)) {
            var match = Pattern.compile("^sasl\\.jaas\\.config=.*username=\"pp\" password=\"([a-f0-9]{64})\";$").matcher(line);
            if (match.matches()) return match.group(1);
        }
        return "";
    }

    static String missing(Set<AclOperation> required, Set<AclOperation> granted) {
        if (granted == null) return "operations unavailable";
        var missing = EnumSet.copyOf(required);
        missing.removeAll(granted);
        return missing.isEmpty() ? "" : "missing " + missing;
    }

    static String failure(Throwable cause) {
        if (cause instanceof AuthenticationException) return "SCRAM authentication failed";
        if (cause instanceof AuthorizationException) return "metadata access denied";
        if (cause instanceof UnknownTopicOrPartitionException) return "topic unavailable";
        return "metadata unverified (" + cause.getClass().getSimpleName() + ")";
    }

    void kafka(String secret) {
        Properties config = new Properties();
        config.setProperty("bootstrap.servers", HOST + ":9094");
        config.setProperty("security.protocol", "SASL_PLAINTEXT");
        config.setProperty("sasl.mechanism", "SCRAM-SHA-512");
        config.setProperty("sasl.jaas.config", "org.apache.kafka.common.security.scram.ScramLoginModule "
                + "required username=\"pp\" password=\"" + secret + "\";");
        config.setProperty("request.timeout.ms", "5000");
        config.setProperty("default.api.timeout.ms", "12000");
        Admin admin = Admin.create(config);
        try {
            var options = new DescribeTopicsOptions().includeAuthorizedOperations(true);
            var futures = admin.describeTopics(TOPICS.keySet(), options).topicNameValues();
            for (String topic : TOPICS.keySet()) {
                try {
                    var grants = futures.get(topic).get(15, TimeUnit.SECONDS).authorizedOperations();
                    String gap = missing(TOPICS.get(topic), grants);
                    report(gap.isEmpty(), topic + " " + (gap.isEmpty() ? TOPICS.get(topic) : gap), ADMIN);
                } catch (ExecutionException ex) {
                    report(false, topic + " " + failure(ex.getCause()), ADMIN);
                    if (ex.getCause() instanceof AuthenticationException) return;
                } catch (InterruptedException | java.util.concurrent.TimeoutException ex) {
                    if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
                    report(false, "Kafka checks incomplete", ADMIN);
                    return;
                }
            }
        } finally {
            admin.close(Duration.ofSeconds(2));
        }
    }

    void live(boolean confirmed) {
        if (!tailscaleOn()) {
            report(false, "Tailscale is off, logged out or not installed", TESTER);
            return;
        }
        boolean matched = false;
        try { matched = tailnet(); } catch (Exception ignored) { /* Do not fall back to public DNS. */ }
        report(matched, "Tailscale peer and MagicDNS match", ADMIN);
        if (!matched) return;
        health("PP Eureka", 8762);
        health("PP Gateway", 8081);
        Path path = Path.of(System.getProperty("user.home"), ".config", "roomscanner-pp", "pp.properties");
        if (!confirmed) report(false, "Kafka skipped until operator confirms access and SCRAM cutover", ADMIN);
        String secret;
        try { secret = password(path); } catch (IOException e) { secret = ""; }
        if (secret.isEmpty()) report(false, "Kafka credential absent, invalid or unsafe file permissions", ADMIN);
        if (!confirmed || secret.isEmpty()) return;
        try { kafka(secret); } catch (RuntimeException e) { report(false, "Kafka " + failure(e), ADMIN); }
    }

    static void dryRun() {
        if (up(200, "{\"status\":\"UP\",") || !up(200, "{\"details\":{},\"status\":\"UP\"}")
                || TOPICS.size() != 25 || !up(200, "{\"status\":\"UP\"}") || up(503, "{\"status\":\"UP\"}")
                || up(200, "{\"status\":\"DOWN\"}") || up(200, "{\"child\":{\"status\":\"UP\"}}")
                || !missing(TOPICS.get("rs.pp.booking.request"), Set.of(READ)).isEmpty()
                || !missing(TOPICS.get("rs.pp.booking.outcome"), Set.of(WRITE)).isEmpty()
                || missing(TOPICS.get("pp.room.events"), Set.of(READ)).isEmpty()
                || missing(Set.of(WRITE), null).isEmpty()
                || !failure(new SaslAuthenticationException("fixture")).startsWith("SCRAM")
                || !failure(new TopicAuthorizationException(Set.of("fixture"))).contains("denied"))
            throw new AssertionError("fixture check failed");
        System.out.println("PASS     offline fixtures only (no live service tested)");
    }

    public static void main(String[] args) {
        String mode = args.length == 1 ? args[0] : "";
        if (mode.equals("--dry-run")) { dryRun(); return; }
        if (!mode.equals("--health") && !mode.equals("--operator-confirmed")) {
            System.err.println("Use --dry-run, --health or --operator-confirmed");
            System.exit(2);
        }
        System.out.println(Instant.now() + " PP Machine 4 readiness");
        var check = new Machine4Check();
        check.live(mode.equals("--operator-confirmed"));
        System.out.println("Blockers: " + check.blockers);
        if (check.blockers > 0) System.exit(1);
    }
}
