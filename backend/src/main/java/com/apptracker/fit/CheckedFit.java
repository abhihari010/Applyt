package com.apptracker.fit;

import java.util.List;

/** Gemini's answer after it was checked. This is what's saved and shown. */
public record CheckedFit(String summary, List<Match> matches, List<Unconfirmed> unconfirmed, List<String> gaps,
        List<String> optionalGaps, List<Rewrite> rewrites) {

    /** reason: why it matches, in Gemini's words. evidence: the lines of the resume it's about, unchanged. */
    public record Match(String requirement, String reason, List<String> evidence) {
    }

    public record Rewrite(String original, String suggestion, String reason) {
    }

    public record Unconfirmed(String requirement, String reason) {
    }
}
