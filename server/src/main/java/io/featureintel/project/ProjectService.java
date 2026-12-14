package io.featureintel.project;

import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.NotFoundException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
public class ProjectService {

    private static final Pattern KEY = Pattern.compile("[a-z0-9][a-z0-9-]{1,62}");

    private final JdbcClient jdbc;

    ProjectService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Project create(String key, String name, String description) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw new BadRequestException("Project key must match " + KEY.pattern());
        }
        long id = jdbc.sql("insert into project(project_key, name, description) values (?, ?, ?) returning id")
                .params(key, name, description)
                .query(Long.class).single();
        return new Project(id, key, name, description);
    }

    public Optional<Project> findByKey(String key) {
        return jdbc.sql("select id, project_key, name, description from project where project_key = ?")
                .param(key)
                .query((rs, i) -> new Project(rs.getLong("id"), rs.getString("project_key"),
                        rs.getString("name"), rs.getString("description")))
                .optional();
    }

    public Project getByKey(String key) {
        return findByKey(key).orElseThrow(() -> new NotFoundException("Project not found: " + key));
    }

    public Project getById(long id) {
        return jdbc.sql("select id, project_key, name, description from project where id = ?")
                .param(id)
                .query((rs, i) -> new Project(rs.getLong("id"), rs.getString("project_key"),
                        rs.getString("name"), rs.getString("description")))
                .optional()
                .orElseThrow(() -> new NotFoundException("Project not found: " + id));
    }

    public List<Project> list() {
        return jdbc.sql("select id, project_key, name, description from project order by project_key")
                .query((rs, i) -> new Project(rs.getLong("id"), rs.getString("project_key"),
                        rs.getString("name"), rs.getString("description")))
                .list();
    }

    /** Returns the domain with this name, creating it if needed (idempotent). */
    @Transactional
    public BusinessDomain ensureDomain(long projectId, String name, int sortOrder) {
        jdbc.sql("""
                        insert into business_domain(project_id, name, sort_order) values (?, ?, ?)
                        on conflict (project_id, name) do nothing""")
                .params(projectId, name, sortOrder)
                .update();
        return jdbc.sql("select id, project_id, name, sort_order from business_domain where project_id = ? and name = ?")
                .params(projectId, name)
                .query(ProjectService::mapDomain)
                .single();
    }

    public List<BusinessDomain> domains(long projectId) {
        return jdbc.sql("select id, project_id, name, sort_order from business_domain where project_id = ? order by sort_order, name")
                .param(projectId)
                .query(ProjectService::mapDomain)
                .list();
    }

    public Optional<BusinessDomain> findDomain(long projectId, long domainId) {
        return jdbc.sql("select id, project_id, name, sort_order from business_domain where project_id = ? and id = ?")
                .params(projectId, domainId)
                .query(ProjectService::mapDomain)
                .optional();
    }

    private static BusinessDomain mapDomain(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new BusinessDomain(rs.getLong("id"), rs.getLong("project_id"), rs.getString("name"), rs.getInt("sort_order"));
    }
}
