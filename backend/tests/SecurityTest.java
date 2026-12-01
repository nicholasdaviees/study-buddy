package tests;

import database.Database;
import database.Flashcards;
import database.FlashcardsDAO;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public class SecurityTest {
    // Opt-in integration tests: use only a disposable MySQL test database.
    private void requireTestDatabase() {
        assumeTrue("true".equals(System.getenv("RUN_DB_SECURITY_TESTS")),
                "Set RUN_DB_SECURITY_TESTS=true and point DB_URL/DB_USER/DB_PASSWORD at a disposable database.");
    }

    @Test
    public void preventsSqlInjection() throws Exception {
        requireTestDatabase();
        try (Fixture fixture = new Fixture()) {
            String text = "O'Reilly'); --";
            fixture.dao.saveFlashcard(fixture.userId, 1L, text, "Answer");
            var ids = fixture.dao.getFlashcardIDsByUserID(fixture.userId);
            assertEquals(1, ids.size());
            Flashcards card = fixture.dao.getFlashcardByID(ids.get(0), fixture.userId);
            assertNotNull(card);
            assertEquals(text, card.frontText);
            assertEquals("Answer", card.backText);
        }
    }

    @Test
    public void protectsUnrelatedRowsDuringDelete() throws Exception {
        requireTestDatabase();
        try (Fixture owner = new Fixture(); Fixture other = new Fixture()) {
            owner.dao.saveFlashcard(owner.userId, 1L, "Keep me", "Answer");
            other.dao.saveFlashcard(other.userId, 1L, "Other card", "Answer");
            long cardId = owner.dao.getFlashcardIDsByUserID(owner.userId).get(0);
            long otherId = other.dao.getFlashcardIDsByUserID(other.userId).get(0);
            assertFalse(owner.dao.deleteFlashcardByID(-1L, owner.userId));
            assertFalse(owner.dao.deleteFlashcardByID(otherId, owner.userId));
            assertNotNull(owner.dao.getFlashcardByID(cardId, owner.userId));
            assertNotNull(other.dao.getFlashcardByID(otherId, other.userId));
            assertNull(owner.dao.getFlashcardByID(otherId, owner.userId));
        }
    }

    @Test
    public void preventsUnsafeGeneratedHtml() throws Exception {
        // Source-level regression check, not a substitute for an actual browser XSS test.
        String js = Files.readString(Path.of("frontend", "app.js"));
        assertTrue(js.contains("document.getElementById(\"flashcard-question\").textContent = card.question"));
        assertTrue(js.contains("answerElement.textContent = card.answer"));
        assertTrue(js.contains("document.getElementById(\"quiz-question\").textContent = question.question"));
        assertTrue(js.contains("choiceButton.textContent = choice"));
        assertFalse(js.matches("(?s).*\\.innerHTML\\s*=\\s*(card\\.|question\\.|choice\\b).*"));
    }

    // Each fixture owns a unique temporary user; cleanup touches only that user's rows.
    private static class Fixture implements AutoCloseable {
        final FlashcardsDAO dao = new FlashcardsDAO();
        final long userId;
        Fixture() throws SQLException {
            try (Connection conn = Database.open();
                 PreparedStatement stmt = conn.prepareStatement(
                         "INSERT INTO users (name,email,password) VALUES (?,?,?)", Statement.RETURN_GENERATED_KEYS)) {
                stmt.setString(1, "Security test");
                stmt.setString(2, UUID.randomUUID() + "@example.invalid");
                stmt.setString(3, "test-only-not-a-login");
                assertEquals(1, stmt.executeUpdate());
                try (ResultSet keys = stmt.getGeneratedKeys()) {
                    assertTrue(keys.next());
                    userId = keys.getLong(1);
                }
            }
        }
        @Override public void close() throws SQLException {
            try (Connection conn = Database.open();
                 PreparedStatement cards = conn.prepareStatement("DELETE FROM flashcards WHERE userID = ?");
                 PreparedStatement user = conn.prepareStatement("DELETE FROM users WHERE userID = ?")) {
                cards.setLong(1, userId);
                cards.executeUpdate();
                user.setLong(1, userId);
                user.executeUpdate();
            }
        }
    }
}
