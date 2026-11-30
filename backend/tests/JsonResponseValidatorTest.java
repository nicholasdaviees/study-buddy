package tests;

import validation.JsonResponseValidator;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class JsonResponseValidatorTest {
    private final JsonResponseValidator validator = new JsonResponseValidator();

    @Test
    public void acceptsValidQuizJson() {
        String json = """
                {"questions":[{"question":"Which is a language?","type":"multiple-choice",
                "choices":["Java","CPU","RAM","SSD"],"answer":"Java"}]}
                """;
        assertDoesNotThrow(() -> validator.validateQuizJson(json, "multiple-choice"));
    }

    @Test
    public void acceptsValidTrueFalseJson() {
        String json = """
                {"questions":[{"question":"Java is a language","type":"true-false","answer":true},
                {"question":"Java is hardware","type":"true-false","answer":false}]}
                """;
        assertDoesNotThrow(() -> validator.validateQuizJson(json, "true-false"));
    }

    @Test
    public void acceptsValidFlashcardJson() {
        assertDoesNotThrow(() -> validator.validateFlashcardJson(
                "{\"flashcards\":[{\"question\":\"What is Java?\",\"answer\":\"A language\"}]}"));
    }

    @Test
    public void acceptsValidAnswerJson() {
        assertDoesNotThrow(() -> validator.validateAnswerJson("{\"found\":true,\"answer\":\"Java\"}"));
        assertDoesNotThrow(() -> validator.validateAnswerJson("{\"found\":false,\"answer\":\"Not in material\"}"));
    }

    @Test
    public void rejectsMalformedJson() {
        assertThrows(IllegalArgumentException.class, () -> validator.validateFlashcardJson("{\"flashcards\":["));
        assertThrows(IllegalArgumentException.class, () -> validator.validateQuizJson("not JSON", "multiple-choice"));
        assertThrows(IllegalArgumentException.class, () -> validator.validateAnswerJson(""));
    }

    @Test
    public void rejectsMissingRequiredFields() {
        assertThrows(IllegalArgumentException.class, () -> validator.validateQuizJson(
                "{\"questions\":[{\"question\":\"Java?\",\"type\":\"true-false\"}]}", "true-false"));
        assertThrows(IllegalArgumentException.class, () -> validator.validateFlashcardJson(
                "{\"flashcards\":[{\"question\":\"Java?\"}]}"));
        assertThrows(IllegalArgumentException.class, () -> validator.validateAnswerJson("{\"answer\":\"Java\"}"));
        assertThrows(IllegalArgumentException.class, () -> validator.validateFlashcardJson("{\"flashcards\":[]}"));
    }

    @Test
    public void rejectsInvalidTrueFalseAnswer() {
        for (String answer : new String[]{"\"true\"", "1", "null", "\"maybe\""}) {
            String json = "{\"questions\":[{\"question\":\"Java?\",\"type\":\"true-false\",\"answer\":" + answer + "}]}";
            assertThrows(IllegalArgumentException.class, () -> validator.validateQuizJson(json, "true-false"));
        }
    }
}
