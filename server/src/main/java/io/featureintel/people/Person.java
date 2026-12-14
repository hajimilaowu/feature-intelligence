package io.featureintel.people;

import java.util.List;

public record Person(long id, long projectId, String displayName, String primaryEmail, List<String> emails) {

    /** Handle used in CODEOWNERS-style references: the local part of the primary email. */
    public String handle() {
        int at = primaryEmail.indexOf('@');
        return at > 0 ? primaryEmail.substring(0, at) : primaryEmail;
    }
}
