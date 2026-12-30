package com.apptracker.fit;

import java.util.List;

/** Interview prep after its line numbers were swapped for the lines. This is what's saved and shown. */
public record CheckedPrep(List<Question> questions) {

    /** story: the lines of the resume to talk about, unchanged. Empty if it has none that fit. */
    public record Question(String question, String why, List<String> story, String tip) {
    }
}
