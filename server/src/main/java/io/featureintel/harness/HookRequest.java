package io.featureintel.harness;

import java.util.List;

/**
 * A hook event as normalized by the local {@code fi-hook.py} adapter. Each AI tool's own payload is mapped into this
 * shape on the developer's machine; prompts, replies and transcripts are never sent.
 *
 * @param tool       claude-code, codex, ...
 * @param event      SessionStart, PostToolUse, Stop or SessionEnd
 * @param sessionId  the tool's own session id
 * @param project    optional project key (needed only when a repository is registered in several projects)
 * @param files      repository-relative paths changed by the tool call (PostToolUse)
 * @param source     SessionStart source (startup, resume, clear, compact, fork)
 * @param reason     SessionEnd reason
 * @param chatHandle the developer's work-chat handle from their plugin config, so lookups can say how to reach them
 */
public record HookRequest(String tool, String event, String sessionId, String project, Repo repository,
                          String userEmail, String model, String source, String toolName, List<String> files,
                          String reason, String chatHandle) {

    public HookRequest(String tool, String event, String sessionId, String project, Repo repository, String userEmail,
                       String model, String source, String toolName, List<String> files, String reason) {
        this(tool, event, sessionId, project, repository, userEmail, model, source, toolName, files, reason, null);
    }

    /** The same event, acting as {@code email} (the owner of a personal token wins over the git email). */
    public HookRequest withUserEmail(String email) {
        return new HookRequest(tool, event, sessionId, project, repository, email, model, source, toolName, files, reason,
                chatHandle);
    }

    /**
     * @param root      absolute path of the local clone
     * @param remoteUrl {@code git remote get-url origin}, if any
     * @param branch    current branch (null when detached)
     * @param headSha   current HEAD
     */
    public record Repo(String root, String remoteUrl, String branch, String headSha) {
    }
}
