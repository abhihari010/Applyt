package com.apptracker.fit;

import java.util.List;

import dev.langchain4j.model.output.structured.Description;
import dev.langchain4j.service.output.OutputParsingException;

/** Questions to expect in an interview. The model fills this in, so the descriptions are instructions to it. */
public record Prep(@Description("The 8 questions, in the order asked for") List<Question> questions) {

    public record Question(
            @Description("The question, as the interviewer would say it") String question,
            @Description("What the interviewer wants to find out, in one short sentence") String why,
            @Description("The numbers of the resume lines that hold the story to tell, at most 3. Empty if none fits") List<Integer> lines,
            @Description("How to answer, in one or two short sentences") String tip) {

        public Question {
            lines = Fit.orEmpty(lines);
        }
    }

    public Prep {
        questions = Fit.orEmpty(questions);
    }

    /** Swaps line numbers for the lines themselves, so a story is always the person's own words. */
    public CheckedPrep checkedAgainst(String resume) {
        List<String> lines = Fit.lines(resume);
        List<CheckedPrep.Question> checked = questions.stream()
                .filter(question -> question.question() != null && !question.question().isBlank())
                .map(question -> new CheckedPrep.Question(question.question(), question.why(),
                        Fit.quotes(lines, question.lines()), question.tip())).toList();
        if (checked.isEmpty()) {
            throw new OutputParsingException("No questions", null);
        }
        return new CheckedPrep(checked);
    }
}
