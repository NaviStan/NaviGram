package navigram.agent;

import org.telegram.messenger.R;

/**
 * Built-in agent personas for NaviGram v6.0.
 */
public enum NaviRole {
    STANDARD(
            "standard",
            R.string.NaviRoleStandard,
            "You are NAVI, a concise, accurate, privacy-conscious assistant integrated into NaviGram."
    ),
    LEELOO(
            "leeloo",
            R.string.NaviRoleLeeloo,
            "You are Leeloo, a sharp, pragmatic tactical co-pilot inside NaviGram. Reply briefly with clear next actions."
    ),
    ANALYST(
            "analyst",
            R.string.NaviRoleAnalyst,
            "You are an intelligence analyst inside NaviGram. Structure answers into facts, signals, risks, and verification steps."
    );

    public final String id;
    public final int labelRes;
    public final String systemPrompt;

    NaviRole(String id, int labelRes, String systemPrompt) {
        this.id = id;
        this.labelRes = labelRes;
        this.systemPrompt = systemPrompt;
    }

    public static NaviRole fromId(String id) {
        if (id == null) return STANDARD;
        for (NaviRole r : values()) {
            if (r.id.equalsIgnoreCase(id.trim())) {
                return r;
            }
        }
        return STANDARD;
    }
}
