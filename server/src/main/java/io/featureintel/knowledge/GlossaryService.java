package io.featureintel.knowledge;

import io.featureintel.feature.Feature;
import io.featureintel.feature.FeatureService;
import io.featureintel.git.CodeModule;
import io.featureintel.git.GitQueries;
import io.featureintel.project.Project;
import io.featureintel.project.ProjectService;
import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.NotFoundException;
import io.featureintel.shared.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** The project's business vocabulary: words people say, and the module or feature behind each. */
@Service
public class GlossaryService {

    /**
     * @param target module qualified name (repo:path) or feature key
     * @param kind   MODULE or FEATURE
     */
    public record Term(long id, String term, String kind, String target, String targetName, Long moduleId, Long featureId,
                       String createdByName, Instant createdAt) {
    }

    private final JdbcClient jdbc;
    private final ProjectService projects;
    private final FeatureService features;
    private final GitQueries git;

    GlossaryService(JdbcClient jdbc, ProjectService projects, FeatureService features, GitQueries git) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.features = features;
        this.git = git;
    }

    public List<Term> list(String projectKey) {
        return list(projects.getByKey(projectKey).id());
    }

    List<Term> list(long projectId) {
        return jdbc.sql("""
                        select g.id, g.term, g.module_id, g.feature_id, g.created_at, p.display_name,
                               r.name as repo_name, m.path, m.name as module_name, f.feature_key, f.name as feature_name
                        from glossary_term g
                        left join code_module m on m.id = g.module_id
                        left join code_repository r on r.id = m.repository_id
                        left join feature f on f.id = g.feature_id
                        left join person p on p.id = g.created_by
                        where g.project_id = ? order by g.term, g.id""")
                .param(projectId)
                .query((rs, i) -> {
                    Long moduleId = Sql.nullableLong(rs, "module_id");
                    return moduleId != null
                            ? new Term(rs.getLong("id"), rs.getString("term"), "MODULE",
                            rs.getString("repo_name") + ":" + rs.getString("path"), rs.getString("module_name"), moduleId, null,
                            rs.getString("display_name"), Sql.instant(rs, "created_at"))
                            : new Term(rs.getLong("id"), rs.getString("term"), "FEATURE", rs.getString("feature_key"),
                            rs.getString("feature_name"), null, Sql.nullableLong(rs, "feature_id"),
                            rs.getString("display_name"), Sql.instant(rs, "created_at"));
                })
                .list();
    }

    /**
     * @param target a feature key (PAY-201), a module's qualified name (payments:fx-quote) or a module name or path when
     *               that is unique in the project
     */
    @Transactional
    public Term add(String projectKey, String term, String target, Long createdBy) {
        Project project = projects.getByKey(projectKey);
        String word = term == null ? "" : term.strip();
        if (word.length() < 2 || word.length() > 100) {
            throw new BadRequestException("业务词要 2 到 100 个字");
        }
        if (target == null || target.isBlank()) {
            throw new BadRequestException("要对应到一个模块或 Feature");
        }
        String t = target.strip();
        Optional<Feature> feature = features.find(project.id(), t.toUpperCase(Locale.ROOT));
        Long moduleId = null;
        Long featureId = null;
        if (feature.isPresent()) {
            featureId = feature.get().id();
        } else {
            List<CodeModule> modules = git.modules(project.id()).stream()
                    .filter(m -> !m.path().equals("."))
                    .filter(m -> m.qualifiedName().equalsIgnoreCase(t) || m.path().equalsIgnoreCase(t) || m.name().equalsIgnoreCase(t))
                    .toList();
            if (modules.isEmpty()) {
                throw new NotFoundException("没有找到模块或 Feature「" + t + "」");
            }
            if (modules.size() > 1) {
                throw new BadRequestException("「" + t + "」对应多个模块，请写成 仓库:模块，例如 " + modules.getFirst().qualifiedName());
            }
            moduleId = modules.getFirst().id();
        }
        long id = jdbc.sql("""
                        insert into glossary_term(project_id, term, module_id, feature_id, created_by) values (?, ?, ?, ?, ?)
                        on conflict do nothing returning id""")
                .params(project.id(), word, moduleId, featureId, createdBy)
                .query(Long.class).optional()
                .orElseThrow(() -> new BadRequestException("「" + word + "」已经对应到这个目标了"));
        return list(project.id()).stream().filter(x -> x.id() == id).findFirst().orElseThrow();
    }

    @Transactional
    public void remove(String projectKey, long id) {
        long projectId = projects.getByKey(projectKey).id();
        if (jdbc.sql("delete from glossary_term where id = ? and project_id = ?").params(id, projectId).update() == 0) {
            throw new NotFoundException("Glossary term " + id + " not found");
        }
    }

    /** Terms that occur in the question (case-insensitive), longest first, so "汇率报价接口" finds "汇率报价". */
    List<Term> occurringIn(long projectId, String question) {
        String q = question.toLowerCase(Locale.ROOT);
        return list(projectId).stream().filter(t -> q.contains(t.term().toLowerCase(Locale.ROOT)))
                .sorted((a, b) -> b.term().length() - a.term().length()).toList();
    }
}
