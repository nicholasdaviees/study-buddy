package tests;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import services.*;
import servlets.*;
import java.io.*;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.Map;
import java.util.function.BiFunction;
import static org.junit.jupiter.api.Assertions.*;

// Tests servlet HTTP contracts without starting a server or calling Ollama.
public class ServletContractTest {
    @Test
    public void uploadsValidPdf() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage();
            pdf.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(pdf, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 700);
                content.showText("Study Buddy notes");
                content.endText();
            }
            pdf.save(bytes);
        }
        byte[] data = bytes.toByteArray();
        Part part = stub(Part.class, (name, args) -> switch (name) {
            case "getSubmittedFileName" -> "notes.pdf";
            case "getContentType" -> "application/pdf";
            case "getSize" -> (long) data.length;
            case "getInputStream" -> new ByteArrayInputStream(data);
            default -> null;
        });
        TaskManager manager = new TaskManager();
        try {
            MaterialService material = new MaterialService(manager) {
                @Override
                public String startPdfProcessing(long ownerId, String path, String name, String type, long size) {
                    try {
                        assertEquals("notes.pdf", name);
                        assertEquals("application/pdf", type);
                        assertEquals(data.length, size);
                        assertArrayEquals(data, Files.readAllBytes(Path.of(path)));
                        return "task-1";
                    } catch (IOException e) { throw new UncheckedIOException(e); }
                    finally {
                        try { Files.deleteIfExists(Path.of(path)); }
                        catch (IOException e) { throw new UncheckedIOException(e); }
                    }
                }
            };
            Reply reply = call(new UploadServlet(), "materialService", material,
                    "POST", null, Map.of(), part);
            assertEquals(202, reply.status);
            assertEquals("task-1", reply.json().getString("taskId"));
        } finally { manager.shutdown(); }
    }

    @Test
    public void rejectsGenerationWithoutReadyMaterial() throws Exception {
        // Verify HTTP mapping when the service reports unavailable material.
        QuizService quiz = new QuizService(null, null, null, null) {
            @Override public String startQuizGeneration(long userId, String id, String type) {
                assertEquals("material-1", id);
                assertEquals("multiple-choice", type);
                throw new IllegalStateException("The material is not ready for generation.");
            }
        };
        Reply reply = call(new QuizServlet(), "quizService", quiz, "POST", null,
                Map.of("materialId", "material-1", "questionType", "multiple-choice"), null);
        assertEquals(503, reply.status);
        assertEquals("The material is not ready for generation.", reply.json().getString("error"));
        FlashcardService flash = new FlashcardService(null, null, null, null) {
            @Override public String startFlashcardGeneration(long userId, String id) {
                assertEquals("material-1", id);
                throw new IllegalStateException("The material is not ready for generation.");
            }
        };
        reply = call(new FlashcardServlet(), "flashcardService", flash, "POST", null,
                Map.of("materialId", "material-1"), null);
        assertEquals(503, reply.status);
        assertEquals("The material is not ready for generation.", reply.json().getString("error"));
    }

    @Test
    public void pollsTaskStatus() throws Exception {
        for (String body : new String[]{"{\"status\":\"QUEUED\"}",
                "{\"status\":\"PROCESSING\"}", "{\"status\":\"COMPLETE\",\"resultId\":\"material-1\"}",
                "{\"status\":\"FAILED\",\"error\":\"Task failed\"}"}) {
            TaskManager manager = new TaskManager() {
                @Override public String getTask(String id) {
                    assertEquals("task-1", id);
                    return body;
                }
            };
            try {
                Reply reply = call(new TaskStatusServlet(), "taskManager", manager,
                        "GET", "/task-1", Map.of(), null);
                assertEquals(200, reply.status);
                assertEquals("no-store", reply.cacheControl);
                assertTrue(new JSONObject(body).similar(reply.json()));
                assertEquals(400, call(new TaskStatusServlet(), "taskManager", manager,
                        "GET", "/", Map.of(), null).status);
            } finally { manager.shutdown(); }
        }
    }

    @Test
    public void deletesFlashcard() throws Exception {
        FlashcardService service = new FlashcardService(null, null, null, null) {
            @Override public void deleteFlashcard(long userId, long id) {
                if (id == 99L) throw new IllegalArgumentException("Flashcard not found.");
                assertEquals(7L, id);
            }
        };
        Reply ok = call(new FlashcardServlet(), "flashcardService", service, "DELETE", "/7", Map.of(), null);
        assertEquals(204, ok.status);
        assertTrue(ok.body.toString().isEmpty());
        assertEquals(404, call(new FlashcardServlet(), "flashcardService", service,
                "DELETE", "/99", Map.of(), null).status);
        assertEquals(400, call(new FlashcardServlet(), "flashcardService", service,
                "DELETE", "/abc", Map.of(), null).status);
    }

    @Test
    public void deletesQuiz() throws Exception {
        QuizService service = new QuizService(null, null, null, null) {
            @Override public void deleteQuiz(long userId, long id) {
                if (id == 99L) throw new IllegalArgumentException("Quiz not found.");
                assertEquals(7L, id);
            }
        };
        Reply ok = call(new QuizServlet(), "quizService", service, "DELETE", "/7", Map.of(), null);
        assertEquals(204, ok.status);
        assertTrue(ok.body.toString().isEmpty());
        assertEquals(404, call(new QuizServlet(), "quizService", service,
                "DELETE", "/99", Map.of(), null).status);
        assertEquals(400, call(new QuizServlet(), "quizService", service,
                "DELETE", "/abc", Map.of(), null).status);
    }

    // Small servlet doubles avoid adding Mockito or a servlet container dependency.
    private static <T> T stub(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> handler.apply(method.getName(), args)));
    }

    private static class Reply {
        int status;
        String cacheControl;
        StringWriter body = new StringWriter();
        JSONObject json() { return new JSONObject(body.toString()); }
    }

    private Reply call(HttpServlet servlet, String key, Object service, String method,
                       String path, Map<String, String> params, Part part) throws Exception {
        ServletContext context = stub(ServletContext.class, (name, args) ->
                name.equals("getAttribute") && key.equals(args[0]) ? service : null);
        ServletConfig config = stub(ServletConfig.class, (name, args) ->
                name.equals("getServletContext") ? context : null);
        servlet.init(config);
        HttpSession session = stub(HttpSession.class, (name, args) -> {
            if ("getAttribute".equals(name) && "userId".equals(args[0])) {
                return 1L;
            }
            return null;
        });
        HttpServletRequest request = stub(HttpServletRequest.class, (name, args) -> switch (name) {
            case "getMethod" -> method;
            case "getPathInfo" -> path;
            case "getParameter" -> params.get(args[0]);
            case "getSession" -> session;
            case "getPart" -> part;
            case "getDateHeader" -> -1L;
            default -> null;
        });
        Reply reply = new Reply();
        PrintWriter writer = new PrintWriter(reply.body);
        HttpServletResponse response = stub(HttpServletResponse.class, (name, args) -> {
            switch (name) {
                case "setStatus" -> reply.status = (Integer) args[0];
                case "setHeader" -> { if ("Cache-Control".equals(args[0])) reply.cacheControl = (String) args[1]; }
                case "getWriter" -> { return writer; }
            }
            return null;
        });
        try { servlet.service(request, response); writer.flush(); return reply; }
        finally { servlet.destroy(); }
    }
}
