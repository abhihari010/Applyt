package com.apptracker.fit;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.fasterxml.jackson.annotation.JsonProperty;

import dev.langchain4j.model.output.structured.Description;

/** How a resume compares to a job. The model fills this in, so the descriptions are instructions to it. */
public record Fit(
        @Description("Requirements and technologies of the job that the resume shows") List<Match> matches,
        @Description("Required things that the resume does not show, a few words each") List<String> gaps,
        @Description("Nice-to-have things, and technologies the job uses but doesn't require, that the resume does not show, a few words each. Never an alternative to something the resume shows, as Rust is in 'Java or Rust' for someone who knows Java") List<String> optionalGaps,
        @Description("At most 4 resume lines worth rewording for this job. Only lines about something the person did or knows, never lines that say what they lack") List<Rewrite> rewrites) {

    private static final String NOT_FOUND = "We couldn't find a line on your resume that shows this.";
    private static final String NOTHING_FOUND = "We couldn't find anything on your resume that shows what this job asks for.";
    private static final String NOT_JUDGED = "We couldn't tell if your resume shows this.";
    private static final String MENTIONED = "Your resume mentions this, but we couldn't tell if it shows what the job asks for.";

    public record Match(
            @Description("The job's requirement, in a few words") String requirement,
            @Description("The numbers of the resume lines that show it best, at most 3") List<Integer> lines) {

        public Match {
            lines = orEmpty(lines);
        }
    }

    public record Rewrite(
            @Description("The number of the resume line. Several if the text runs over more than one line") List<Integer> lines,
            @Description("The reworded line. Says nothing that the original line doesn't: no new skills, tools, numbers or results") String suggestion,
            @Description("Why this helps for this job, in one short sentence") String reason) {

        public Rewrite {
            lines = orEmpty(lines);
        }
    }

    // The model may leave a list out, or put a null in one.
    public Fit {
        matches = orEmpty(matches);
        gaps = orEmpty(gaps);
        optionalGaps = orEmpty(optionalGaps);
        rewrites = orEmpty(rewrites);
    }

    /** What a second look rejected, and a summary of what was left. */
    public record Review(
            @Description("One verdict for each match") List<Verdict> matches,
            @Description("The numbers of the reworded lines that claim something the original doesn't") List<Integer> rewrites,
            @Description("Two sentences at most, speaking to the person as 'you': how well the resume fits, and what matters most to fix. Counts matches whose quotes don't show the requirement as not shown") String summary) {

        public Review {
            matches = orEmpty(matches);
            rewrites = orEmpty(rewrites);
        }
    }

    public record Verdict(
            @JsonProperty(required = true) @Description("The match's number") int number,
            @JsonProperty(required = true) @Description("Whether the quotes show the requirement") boolean shown,
            @JsonProperty(required = true) @Description("One short sentence, speaking to the person as 'you': what in the quotes shows it, or what they don't show") String reason) {
    }

    /** The resume as the model sees it, so it can point to a line instead of copying it. */
    public static String numbered(String resume) {
        List<String> lines = lines(resume);
        return IntStream.range(0, lines.size()).mapToObj(i -> "[" + (i + 1) + "] " + lines.get(i))
                .collect(Collectors.joining("\n"));
    }

    /**
     * Swaps line numbers for the lines themselves. Keeps a match only if it has lines and a second look says
     * that they show the requirement, and why. The others are listed as unconfirmed, with the reason. Rewrites are dropped
     * if they change nothing or claim more than the original did. A gap that the resume names is unconfirmed, not missing.
     */
    public CheckedFit checkedAgainst(String resume, Function<String, Review> reviewer) {
        List<String> lines = lines(resume);
        String words = words(resume);
        // The same order and size as matches, so a number means the same match everywhere.
        List<CheckedFit.Match> quoted = matches.stream()
                .map(match -> new CheckedFit.Match(match.requirement(), null, quotes(lines, match.lines()))).toList();
        List<CheckedFit.Rewrite> reworded = rewrites.stream()
                .map(rewrite -> new CheckedFit.Rewrite(String.join(" ", quotes(lines, rewrite.lines())),
                        rewrite.suggestion(), rewrite.reason()))
                .filter(rewrite -> !rewrite.original().isEmpty() && changesWords(rewrite)).toList();
        List<String> missing = gaps.stream().filter(gap -> !isIn(words, gap)).toList();
        Review review = review(quoted, reworded, missing, reviewer);

        List<CheckedFit.Match> confirmed = new ArrayList<>();
        List<CheckedFit.Unconfirmed> unconfirmed = new ArrayList<>();
        for (int i = 0; i < quoted.size(); i++) {
            CheckedFit.Match match = quoted.get(i);
            int number = i + 1;
            if (match.evidence().isEmpty()) {
                unconfirmed.add(new CheckedFit.Unconfirmed(match.requirement(), NOT_FOUND));
                continue;
            }
            Verdict verdict = review.matches().stream().filter(v -> v.number() == number).findFirst()
                    .orElse(new Verdict(number, false, NOT_JUDGED));
            if (verdict.shown()) {
                confirmed.add(new CheckedFit.Match(match.requirement(), verdict.reason(), match.evidence()));
            } else {
                unconfirmed.add(new CheckedFit.Unconfirmed(match.requirement(), verdict.reason()));
            }
        }
        Stream.concat(gaps.stream(), optionalGaps.stream()).filter(gap -> isIn(words, gap)).distinct()
                .forEach(gap -> unconfirmed.add(new CheckedFit.Unconfirmed(gap, MENTIONED)));
        List<CheckedFit.Rewrite> honest = new ArrayList<>();
        for (int i = 0; i < reworded.size(); i++) {
            if (!review.rewrites().contains(i + 1)) {
                honest.add(reworded.get(i));
            }
        }
        return new CheckedFit(review.summary(), confirmed, unconfirmed, missing,
                optionalGaps.stream().filter(gap -> !isIn(words, gap)).toList(), honest);
    }

    private static Review review(List<CheckedFit.Match> quoted, List<CheckedFit.Rewrite> reworded,
            List<String> missing, Function<String, Review> reviewer) {
        StringBuilder text = new StringBuilder("MATCHES\n");
        for (int i = 0; i < quoted.size(); i++) {
            if (!quoted.get(i).evidence().isEmpty()) {
                text.append(i + 1).append(". Requirement: ").append(quoted.get(i).requirement())
                        .append("\n   Quotes: \"").append(String.join("\", \"", quoted.get(i).evidence())).append("\"\n");
            }
        }
        text.append("REWORDED LINES\n");
        for (int i = 0; i < reworded.size(); i++) {
            text.append(i + 1).append(". Original: ").append(reworded.get(i).original())
                    .append("\n   Reworded: ").append(reworded.get(i).suggestion()).append("\n");
        }
        // Only for the summary.
        text.append("NOT SHOWN\n");
        quoted.stream().filter(match -> match.evidence().isEmpty())
                .forEach(match -> text.append("- ").append(match.requirement()).append("\n"));
        missing.forEach(gap -> text.append("- ").append(gap).append("\n"));
        boolean nothingToReview = reworded.isEmpty() && quoted.stream().allMatch(match -> match.evidence().isEmpty());
        return nothingToReview ? new Review(null, null, NOTHING_FOUND) : reviewer.apply(text.toString());
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list.stream().filter(Objects::nonNull).toList();
    }

    private static boolean changesWords(CheckedFit.Rewrite rewrite) {
        return rewrite.suggestion() != null && !words(rewrite.suggestion()).isBlank()
                && !words(rewrite.suggestion()).equals(words(rewrite.original()));
    }

    /**
     * Joins lines that a PDF broke in two. Text pasted without line breaks is one huge line, so that is split into
     * sentences and bullets.
     */
    private static List<String> lines(String resume) {
        List<String> joined = new ArrayList<>();
        String above = "";
        for (String line : resume.lines().map(String::strip).toList()) {
            if (continues(above, line)) {
                // A soft hyphen only marks where a word was split. A real one may belong there, as in full-stack.
                line = above.endsWith("\u00AD") ? above.substring(0, above.length() - 1) + line
                        : above + (above.matches(".*[-\u2010]") ? "" : " ") + line;
                joined.remove(joined.size() - 1);
            }
            joined.add(line);
            above = line;
        }
        return joined.stream()
                .flatMap(line -> line.length() <= 300 ? Stream.of(line)
                        : Stream.of(line.split("(?<=[.!?;])\\s+|\\s+(?=[•●▪◦])")))
                .map(String::strip).filter(line -> !line.isEmpty()).toList();
    }

    /**
     * After a split word, a comma or a word that can't end a line, in the middle of a list, or starting in lowercase. Not for a bullet (Word uses "o" for some), an
     * email or a link. The length stops a resume written all in lowercase from becoming one line.
     */
    private static boolean continues(String above, String line) {
        if (above.isEmpty() || above.length() > 300 || !line.matches("[\\p{L}\\p{N}(].*") || line.startsWith("o ")) {
            return false;
        }
        return above.matches(".*\\p{L}[-\u2010\u00AD]") && Character.isLetter(line.charAt(0)) || above.endsWith(",")
                || Character.isLowerCase(line.charAt(0)) && !line.split("\\s", 2)[0].matches(".*[@/.].+")
                || above.matches(".*\\s(a|an|the|and|or|of|to|for|in|on|at|by|with|from|over)")
                // "…, Database" then "Management Systems, …". Only after a long line, since a short one wasn't wrapped.
                || above.length() >= 80 && above.matches(".*,.*,\\s*[^\\s,.;:]+(\\s[^\\s,.;:]+){0,2}")
                        && line.matches("[^,.;:]{1,40},.*");
    }

    /** The lines with these numbers, in the resume's order and without their bullets. Skips numbers that don't exist. */
    private static List<String> quotes(List<String> lines, List<Integer> numbers) {
        return IntStream.range(0, lines.size()).filter(i -> numbers.contains(i + 1))
                .mapToObj(i -> lines.get(i).replaceFirst("^[^\\p{L}\\p{N}]\\s+", "")).distinct().toList();
    }

    private static boolean isIn(String resumeWords, String text) {
        return text != null && !words(text).isBlank() && resumeWords.contains(words(text));
    }

    /**
     * Only the words, since pasted resumes have odd line breaks, bullets and quotes. Keeps the + and # that end
     * a word, as in C++ and C#. Spaces keep words whole. NFKC turns the joined letters in PDFs, such as the one
     * character for "ffi", into plain ones, and accents into one form. Cf is invisible characters.
     */
    private static String words(String text) {
        return " " + Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("\\p{Cf}", "")
                .replaceAll("(?<![\\p{L}\\p{N}+#])[+#]+|[^\\p{L}\\p{N}+#]+", " ")
                .replaceAll(" +", " ").strip() + " ";
    }
}
