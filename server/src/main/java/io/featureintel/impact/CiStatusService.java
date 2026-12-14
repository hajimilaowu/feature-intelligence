package io.featureintel.impact;

import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/** Records CI results reported for commits; the latest report per check name wins. */
@Service
public class CiStatusService {

    private final JdbcClient jdbc;

    CiStatusService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Views.CiCheck record(long repositoryId, String sha, String name, String state, String url) {
        if (sha == null || !sha.matches("[0-9a-fA-F]{7,64}")) {
            throw new BadRequestException("sha must be a commit hash");
        }
        String checkName = name == null || name.isBlank() ? "ci" : name.trim();
        if (checkName.length() > 200) {
            throw new BadRequestException("name is too long");
        }
        CiState parsed = CiState.parse(state);
        String prefix = sha.toLowerCase(Locale.ROOT);
        List<String> known = jdbc.sql("""
                        select sha from git_commit where repository_id = ? and sha like ?
                        union select sha from integration_change where repository_id = ? and sha like ? limit 2""")
                .params(repositoryId, prefix + "%", repositoryId, prefix + "%").query(String.class).list();
        String fullSha = known.size() == 1 ? known.getFirst() : prefix;
        jdbc.sql("""
                        insert into ci_status(repository_id, sha, name, state, url) values (?, ?, ?, ?, ?)
                        on conflict (repository_id, sha, name) do update set state = excluded.state, url = excluded.url, updated_at = now()""")
                .params(repositoryId, fullSha, checkName, parsed.name(), url)
                .update();
        return checks(repositoryId, List.of(fullSha)).get(fullSha).checks().stream()
                .filter(c -> c.name().equals(checkName)).findFirst().orElseThrow();
    }

    /** CI summary for each sha; shas without reports get UNKNOWN. */
    public Map<String, Views.Ci> checks(long repositoryId, Collection<String> shas) {
        Map<String, List<Views.CiCheck>> bySha = new HashMap<>();
        if (!shas.isEmpty()) {
            jdbc.sql("select sha, name, state, url, updated_at from ci_status where repository_id = :repo and sha in (:shas) order by name")
                    .param("repo", repositoryId).param("shas", new ArrayList<>(new HashSet<>(shas)))
                    .query((rs, i) -> {
                        bySha.computeIfAbsent(rs.getString("sha"), s -> new ArrayList<>()).add(new Views.CiCheck(
                                rs.getString("name"), CiState.valueOf(rs.getString("state")), rs.getString("url"),
                                Sql.instant(rs, "updated_at")));
                        return null;
                    }).list();
        }
        Map<String, Views.Ci> result = new HashMap<>();
        for (String sha : shas) {
            List<Views.CiCheck> checks = bySha.getOrDefault(sha, List.of());
            result.put(sha, new Views.Ci(CiState.overall(checks.stream().map(Views.CiCheck::state).toList()), checks));
        }
        return result;
    }
}
