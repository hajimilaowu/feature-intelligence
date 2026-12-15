package io.featureintel.people;

import io.featureintel.shared.NotFoundException;
import io.featureintel.shared.Source;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * People and their git identities. One person may commit with several emails; identities are
 * merged by email (case-insensitive). Manual merging is planned for a later phase.
 */
@Service
public class PersonService {

    static final int MAX_CHAT_HANDLE = 200;

    private final JdbcClient jdbc;
    private final ContactProperties contactProperties;

    PersonService(JdbcClient jdbc, ContactProperties contactProperties) {
        this.jdbc = jdbc;
        this.contactProperties = contactProperties;
    }

    /** What the team calls its work chat. */
    public String chatName() {
        return contactProperties.chatName();
    }

    /** How to reach the person directly: email, work-chat handle and, when configured, a link that opens a chat. */
    public Contact contact(Person person) {
        return Contact.of(person, contactProperties);
    }

    /**
     * Sets the work-chat handle of everyone who commits with {@code email}, in every project: a person sets it once,
     * from the AI tool plugin, and every project's lookups show it. Returns how many people were updated.
     */
    @Transactional
    public int setChatHandleByEmail(String email, String chatHandle) {
        String handle = cleanHandle(chatHandle);
        if (handle == null || email == null || email.isBlank()) {
            return 0;
        }
        return jdbc.sql("""
                        update person set chat_handle = ?, updated_at = now()
                        where id in (select person_id from person_identity where email = ?)
                          and chat_handle is distinct from ?""")
                .params(handle, normalize(email), handle).update();
    }

    /** Sets or clears one person's work-chat handle (from the web page). */
    @Transactional
    public Person setChatHandle(long personId, String chatHandle) {
        Person p = get(personId);
        String handle = cleanHandle(chatHandle);
        List<String> emails = p.emails().isEmpty() ? List.of(p.primaryEmail()) : p.emails();
        jdbc.sql("""
                        update person set chat_handle = ?, updated_at = now()
                        where id = ? or id in (select person_id from person_identity where email in (:emails))""".replace(":emails",
                        String.join(",", Collections.nCopies(emails.size(), "?"))))
                .params(concat(handle, personId, emails)).update();
        return get(personId);
    }

    private static Object[] concat(String handle, long personId, List<String> emails) {
        List<Object> params = new ArrayList<>();
        params.add(handle);
        params.add(personId);
        params.addAll(emails);
        return params.toArray();
    }

    private static String cleanHandle(String chatHandle) {
        if (chatHandle == null || chatHandle.isBlank()) {
            return null;
        }
        String h = chatHandle.strip();
        if (h.length() > MAX_CHAT_HANDLE || h.chars().anyMatch(Character::isISOControl)) {
            throw new io.featureintel.shared.BadRequestException("chat handle must be at most " + MAX_CHAT_HANDLE + " printable characters");
        }
        return h;
    }

    /** Resolves a git identity to a person, creating the person on first sight. Idempotent. */
    @Transactional
    public long resolveIdentity(long projectId, String email, String name) {
        String normalized = normalize(email);
        Optional<Long> existing = jdbc.sql("select person_id from person_identity where project_id = ? and email = ?")
                .params(projectId, normalized)
                .query(Long.class).optional();
        if (existing.isPresent()) {
            return existing.get();
        }
        String displayName = (name == null || name.isBlank()) ? normalized : name;
        jdbc.sql("""
                        insert into person(project_id, display_name, primary_email, source) values (?, ?, ?, ?)
                        on conflict (project_id, primary_email) do nothing""")
                .params(projectId, displayName, normalized, Source.GIT.name())
                .update();
        long personId = jdbc.sql("select id from person where project_id = ? and primary_email = ?")
                .params(projectId, normalized)
                .query(Long.class).single();
        jdbc.sql("""
                        insert into person_identity(project_id, person_id, email, name) values (?, ?, ?, ?)
                        on conflict (project_id, email) do nothing""")
                .params(projectId, personId, normalized, name)
                .update();
        return personId;
    }

    /**
     * Resolves a CODEOWNERS-style owner reference: an email, or an {@code @handle} matched against
     * the local part of known emails. Team references ({@code @org/team}) are not resolved.
     */
    public Optional<Person> resolveOwnerReference(long projectId, String reference) {
        if (reference == null || reference.isBlank() || reference.contains("/")) {
            return Optional.empty();
        }
        if (reference.contains("@") && !reference.startsWith("@")) {
            return jdbc.sql("select person_id from person_identity where project_id = ? and email = ?")
                    .params(projectId, normalize(reference))
                    .query(Long.class).optional().map(this::get);
        }
        String handle = reference.startsWith("@") ? reference.substring(1).toLowerCase(Locale.ROOT) : reference.toLowerCase(Locale.ROOT);
        List<Long> ids = jdbc.sql("""
                        select distinct person_id from person_identity
                        where project_id = ? and split_part(email, '@', 1) = ?""")
                .params(projectId, handle)
                .query(Long.class).list();
        return ids.size() == 1 ? Optional.of(get(ids.getFirst())) : Optional.empty();
    }

    /** The person who commits with this email in the project, if any (used to link a signed-in user to their work). */
    public Optional<Person> byEmail(long projectId, String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        return jdbc.sql("select person_id from person_identity where project_id = ? and email = ?")
                .params(projectId, normalize(email))
                .query(Long.class).optional().map(this::get);
    }

    public Person get(long personId) {
        return findAll("where p.id = ?", personId).stream().findFirst()
                .orElseThrow(() -> new NotFoundException("Person not found: " + personId));
    }

    public List<Person> list(long projectId) {
        return findAll("where p.project_id = ?", projectId);
    }

    public Map<Long, Person> byId(long projectId) {
        Map<Long, Person> map = new LinkedHashMap<>();
        list(projectId).forEach(p -> map.put(p.id(), p));
        return map;
    }

    private List<Person> findAll(String where, Object param) {
        Map<Long, Person> result = new LinkedHashMap<>();
        Map<Long, List<String>> emails = new HashMap<>();
        jdbc.sql("""
                        select p.id, p.project_id, p.display_name, p.primary_email, p.chat_handle, i.email
                        from person p left join person_identity i on i.person_id = p.id
                        """ + where + " order by p.display_name, i.email")
                .param(param)
                .query(rs -> {
                    long id = rs.getLong("id");
                    List<String> list = emails.computeIfAbsent(id, k -> new ArrayList<>());
                    String email = rs.getString("email");
                    if (email != null) {
                        list.add(email);
                    }
                    result.putIfAbsent(id, new Person(id, rs.getLong("project_id"), rs.getString("display_name"),
                            rs.getString("primary_email"), list, rs.getString("chat_handle")));
                });
        return new ArrayList<>(result.values());
    }

    private static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }
}
