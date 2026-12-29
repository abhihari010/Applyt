package com.apptracker.fit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.endsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FitTest {

    private final FitChecker checker = mock(FitChecker.class);

    private CheckedFit check(String resume, Integer... lines) {
        when(checker.review(any())).thenReturn(new Fit.Review(null, null, ""));
        return new Fit(List.of(new Fit.Match("Skill", List.of(lines))), null, null, null).checkedAgainst(resume, checker);
    }

    private static Fit.Rewrite rewrite(int line, String suggestion) {
        return new Fit.Rewrite(List.of(line), suggestion, "");
    }

    @Test
    void numbersTheLinesThatHaveText() {
        assertThat(Fit.numbered("Jane Doe\r\n\n  • Built APIs\n")).isEqualTo("[1] Jane Doe\n[2] • Built APIs");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "'• Tuned Postgre-\nSQL queries' | [1] • Tuned Postgre-SQL queries",
            "'Led develop\u00AD\r\nment' | [1] Led development",
            "'Built APIs in Java,\n2M users' | [1] Built APIs in Java, 2M users",
            "'Led a team through a\ncheckout\nredesign' | [1] Led a team through a checkout redesign",
            "'Skills: Java,\n• Led a team' | '[1] Skills: Java,\n[2] • Led a team'",
            "'Led a team\no built APIs' | '[1] Led a team\n[2] o built APIs'",
            "'Jane Doe\njane@example.com\ngithub.com/jane' | '[1] Jane Doe\n[2] jane@example.com\n[3] github.com/jane'",
            "'2023 -\nBrightpay' | '[1] 2023 -\n[2] Brightpay'",
            "'Brightpay\n\nled a team' | '[1] Brightpay\n[2] led a team'"})
    void joinsLinesThatAPdfBroke(String resume, String numbered) {
        assertThat(Fit.numbered(resume)).isEqualTo(numbered);
    }

    @Test
    void doesNotJoinAWholeLowercaseResume() {
        assertThat(Fit.numbered("built apis in java\n".repeat(100)).lines().count()).isGreaterThan(5);
    }

    @Test
    void splitsAResumePastedAsOneLine() {
        String filler = "Worked on the internal dashboard with a small team. ".repeat(6);
        assertThat(Fit.numbered(filler + "Built APIs in Node.js • Led a team of 3")).endsWith(
                "[7] Built APIs in Node.js\n[8] • Led a team of 3");
    }

    @Test
    void showsTheLinesInOrderWithoutBulletsAndSkipsNumbersThatDoNotExist() {
        assertThat(check("Jane Doe\n• Built APIs\n- Led a team\n+1 555 0100", 4, 3, 0, 2, 3, 99, -1).matches().get(0).evidence())
                .containsExactly("Built APIs", "Led a team", "+1 555 0100");
    }

    @Test
    void aMatchWithoutARealLineIsUnconfirmed() {
        CheckedFit fit = check("Wrote Java", 2);
        assertThat(fit.matches()).isEmpty();
        assertThat(fit.unconfirmed()).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Wrote C++ and Java | C++ | true",
            "Wrote C++ and Java | C | false",
            "Wrote JavaScript | Java | false",
            "Improved e\uFB03ciency | Efficiency | true",
            "Cafe\u0301 app | Caf\u00E9 | true"})
    void knowsIfTheResumeNamesAGap(String resume, String gap, boolean named) {
        CheckedFit fit = new Fit(null, List.of(gap), null, null).checkedAgainst(resume, checker);
        assertThat(fit.gaps()).hasSize(named ? 0 : 1);
        assertThat(fit.unconfirmed()).hasSize(named ? 1 : 0);
    }

    @Test
    void aGapThatTheResumeNamesIsUnconfirmedInstead() {
        when(checker.review(any())).thenReturn(new Fit.Review(null, null, ""));
        CheckedFit fit = new Fit(List.of(new Fit.Match("Java", List.of(1))), List.of("Kafka", "Rust"),
                List.of("Docker", "Go"), null).checkedAgainst("Skills: Java, Kafka, Docker", checker);
        assertThat(fit.gaps()).containsExactly("Rust");
        assertThat(fit.optionalGaps()).containsExactly("Go");
        assertThat(fit.unconfirmed()).extracting(CheckedFit.Unconfirmed::requirement).containsExactly("Kafka", "Docker");
        verify(checker).review(endsWith("NOT SHOWN\n- Rust\n"));
    }

    @Test
    void theSummaryComesFromTheReviewWhichIsToldWhatIsMissing() {
        when(checker.review(any())).thenReturn(new Fit.Review(null, null, "Strong on Java."));
        CheckedFit fit = new Fit(List.of(new Fit.Match("Java", List.of(1)),
                new Fit.Match("Kubernetes", List.of())), List.of("Kafka"), null, null)
                .checkedAgainst("Wrote Java", checker);

        assertThat(fit.summary()).isEqualTo("Strong on Java.");
        verify(checker).review(endsWith("NOT SHOWN\n- Kubernetes\n- Kafka\n"));
    }

    @Test
    void dropsRewritesThatChangeNothing() {
        when(checker.review(any())).thenReturn(new Fit.Review(null, null, ""));
        CheckedFit fit = new Fit(null, null, null, List.of(rewrite(1, "Wrote Java."),
                rewrite(1, null), rewrite(1, " "), rewrite(2, "Not a line"),
                rewrite(1, "Built Java services"))).checkedAgainst("Wrote Java", checker);
        assertThat(fit.rewrites()).extracting(CheckedFit.Rewrite::suggestion).containsExactly("Built Java services");
    }

    @Test
    void doesNotAskForAReviewWhenNoLineIsReal() {
        assertThat(check("Wrote Java", 2).summary()).startsWith("We couldn't find anything");
        verify(checker, never()).review(any());
    }
}
