package cn.iocoder.yudao.module.infra.service.ops.log;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

/** Only enumerated Log4j2 files under the local instance directory can be queried. */
@Service
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsLogSearch {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern ARCHIVE = Pattern.compile(
            "(application|error|access|alert|performance)-\\d{4}-\\d{2}-\\d{2}-\\d{1,12}\\.log");
    private static final long BUDGET = 64L * 1024 * 1024;
    // An exact ID must cover the normal retention set (200 MiB archives + five active 10 MiB files).
    private static final long TRACE_BUDGET = 256L * 1024 * 1024;
    private static final int EXPORT_LIMIT = 1000;
    private final Path directory;
    private final String instance;

    public OpsLogSearch(@Value("${fazemes.ops.log-dir:logs}") String directory,
                        @Value("${fazemes.ops.instance-id}") String instance) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
        this.instance = instance;
    }

    public record Query(String category, String level, String instance, String route, String keyword,
                        String traceId, String source, String archive, Long from, Long to,
                        Integer pageNo, Integer pageSize) {}
    public record Hit(String file, OpsLogEntry entry) {}
    public record Page(List<Hit> rows, int total, boolean partial, int skipped, List<String> archives,
                       String instance, long until, int limit) {}
    private record FileInfo(Path path, String category, long size, long changed) {}
    private static final Comparator<Hit> BY_TIME = Comparator.comparingLong((Hit h) -> h.entry.time())
            .thenComparing(Hit::file).thenComparing(h -> Objects.toString(h.entry.traceId(), ""))
            .thenComparing(h -> Objects.toString(h.entry.logger(), ""));

    public Page search(Query q, boolean export) {
        if (q == null) throw exception(BAD_REQUEST);
        String category = text(q.category, 16);
        String level = text(q.level, 8);
        String node = text(q.instance, 80);
        String trace = text(q.traceId, 32);
        String route = text(q.route, 240);
        String keyword = text(q.keyword, 100).toLowerCase(Locale.ROOT);
        String source = text(q.source, 12);
        String archive = text(q.archive, 64);
        long from = q.from == null ? 0 : q.from;
        long until = q.to == null ? System.currentTimeMillis() : q.to;
        int page = export || q.pageNo == null ? 1 : q.pageNo;
        int size = export ? EXPORT_LIMIT : q.pageSize == null ? 20 : q.pageSize;
        if ((!category.isEmpty() && !OpsLogEntry.CATEGORIES.contains(category))
                || (!level.isEmpty() && !OpsLogEntry.LEVELS.contains(level))
                || (!trace.isEmpty() && !trace.matches("[a-f0-9]{32}"))
                || !Set.of("", "active", "archive", "all").contains(source)
                || (!archive.isEmpty() && !ARCHIVE.matcher(archive).matches())
                || from < 0 || until < from || page < 1 || size < 1 || (!export && size > 100)
                || (long) page * size > 5000) throw exception(BAD_REQUEST);

        List<FileInfo> files = new ArrayList<>();
        List<String> archives = new ArrayList<>();
        boolean partial = false;
        try {
            if (trustedDirectory(directory)) {
                if (!"archive".equals(source) && archive.isEmpty()) {
                    for (String kind : OpsLogEntry.CATEGORIES) {
                        if (category.isEmpty() || category.equals(kind)) add(files, directory.resolve(kind + ".log"), kind);
                    }
                }
                Path folder = directory.resolve("archive");
                if (!"active".equals(source) && trustedDirectory(folder)) {
                    try (var list = Files.list(folder)) {
                        for (Path file : (Iterable<Path>) list::iterator) {
                            String name = file.getFileName().toString();
                            var match = ARCHIVE.matcher(name);
                            if (!match.matches() || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                            if (!category.isEmpty() && !category.equals(match.group(1))) continue;
                            archives.add(name);
                            if (archive.isEmpty() || archive.equals(name)) add(files, file, match.group(1));
                        }
                    }
                }
            } else {
                partial = true;
            }
        } catch (IOException failure) {
            partial = true;
        }
        files.sort(Comparator.comparingLong(FileInfo::changed).reversed());
        archives.sort(Comparator.reverseOrder());
        PriorityQueue<Hit> latest = new PriorityQueue<>(BY_TIME);
        int total = 0;
        int skipped = 0;
        long bytes = 0;
        int scanned = 0;
        long budget = trace.isEmpty() ? BUDGET : TRACE_BUDGET;
        for (FileInfo file : files) {
            if (++scanned > 128 || (bytes += file.size) > budget) {
                partial = true;
                break;
            }
            try (var input = Files.newInputStream(file.path, LinkOption.NOFOLLOW_LINKS);
                 var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.length() > 32768) {
                        skipped++;
                        continue;
                    }
                    // Log4j2 writes lower-case hex IDs literally. Skip decoding unrelated events but
                    // still validate the complete record, tenant instance and ID for every candidate.
                    if (!trace.isEmpty() && line.startsWith("{\"time\":") && line.endsWith("}")
                            && !line.contains(trace) && !line.contains("\\u")) continue;
                    OpsLogEntry entry;
                    try {
                        entry = JSON.readValue(line, OpsLogEntry.class);
                    } catch (IOException | RuntimeException malformed) {
                        skipped++;
                        continue;
                    }
                    if (entry == null || !file.category.equals(entry.category()) || !instance.equals(entry.instance())
                            || (!node.isEmpty() && !node.equals(entry.instance()))
                            || entry.time() < from || entry.time() > until
                            || (!level.isEmpty() && !level.equals(entry.level()))
                            || (!trace.isEmpty() && !trace.equals(entry.traceId()))
                            || (!route.isEmpty() && !Objects.toString(entry.route(), "").contains(route))
                            || (!keyword.isEmpty() && !entry.toString().toLowerCase(Locale.ROOT).contains(keyword))) continue;
                    total++;
                    latest.add(new Hit(file.path.getFileName().toString(), entry));
                    if (latest.size() > page * size) latest.poll();
                }
            } catch (IOException failure) {
                partial = true;
            }
        }
        List<Hit> rows = latest.stream().sorted(BY_TIME.reversed()).skip((long) (page - 1) * size).toList();
        return new Page(rows, total, partial || skipped != 0, skipped, archives, instance, until,
                export ? EXPORT_LIMIT : 5000);
    }

    private static boolean trustedDirectory(Path path) throws IOException {
        return Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && path.toRealPath().equals(path);
    }

    private static void add(List<FileInfo> files, Path path, String category) throws IOException {
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            files.add(new FileInfo(path, category, Files.size(path), Files.getLastModifiedTime(path).toMillis()));
        }
    }

    private static String text(String value, int max) {
        if (value == null) return "";
        if (value.length() > max || value.chars().anyMatch(Character::isISOControl)) throw exception(BAD_REQUEST);
        return value.trim();
    }
}
