package quiz.model;

public enum QuizMode {
    LIST,
    ABCD,
    PAIRS,
    SIX_DEGREES,
    CONNECTIVITY,
    CATEGORIZE,
    ORDERING;

    public boolean usesConnectionFields() {
        return this == SIX_DEGREES || this == CONNECTIVITY;
    }
}
