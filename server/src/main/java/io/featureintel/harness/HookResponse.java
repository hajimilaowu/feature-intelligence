package io.featureintel.harness;

/**
 * @param context    text to inject into the AI session (SessionStart only), or null
 * @param featureKey feature the session works on, if known
 * @param stage      PERSONAL or SHARED, if the repository is known
 * @param message    short human-readable status for the hook's log
 */
public record HookResponse(boolean recognized, Long sessionId, String project, String repository, String branch,
                           String featureKey, String stage, String context, String message) {

    static HookResponse unknown(String message) {
        return new HookResponse(false, null, null, null, null, null, null, null, message);
    }
}
