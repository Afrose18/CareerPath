import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.ByteArrayOutputStream;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

public final class Main {
    private static final int PORT = Integer.parseInt(System.getenv().getOrDefault("CAREERPATH_PORT", "8080"));
    private static final int MAX_REQUEST_BYTES = 7 * 1024 * 1024;
    private static final int MAX_UPLOAD_BYTES = 4 * 1024 * 1024;
    private static final long SESSION_LIFETIME_MILLIS = 12L * 60 * 60 * 1000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, Session> SESSIONS = new ConcurrentHashMap<>();
    private static final Path PUBLIC_ROOT = Paths.get(
            System.getProperty("careerpath.publicDir", "public")).toAbsolutePath().normalize();
    private static final List<Map<String, Object>> CAREERS = createCareers();

    private Main() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 1 && "--create-admin".equals(args[0])) {
            createAdminAccount();
            return;
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", PORT), 0);
        server.createContext("/", Main::handle);
        server.setExecutor(Executors.newFixedThreadPool(
                Math.max(4, Runtime.getRuntime().availableProcessors())));
        server.start();
        System.out.println("CareerPath server listening at http://localhost:" + PORT);
        System.out.println("Static files: " + PUBLIC_ROOT);
    }

    private static void handle(HttpExchange exchange) throws IOException {
        addCommonHeaders(exchange.getResponseHeaders());
        String method = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
        if ("OPTIONS".equals(method)) {
            exchange.getResponseHeaders().set("Allow", "GET, POST, OPTIONS");
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }

        try {
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/api/")) {
                handleApi(exchange, method, path);
            } else {
                serveStatic(exchange, method, path);
            }
        } catch (ApiException e) {
            sendJson(exchange, e.status, error(e.getMessage()));
        } catch (SQLException e) {
            e.printStackTrace(System.err);
            sendJson(exchange, 503, error(databaseErrorMessage(e)));
        } catch (IllegalArgumentException e) {
            sendJson(exchange, 400, error(e.getMessage()));
        } catch (Exception e) {
            e.printStackTrace(System.err);
            sendJson(exchange, 500, error("An unexpected server error occurred."));
        } finally {
            exchange.close();
        }
    }

    private static void handleApi(HttpExchange exchange, String method, String path)
            throws IOException, SQLException {
        if (("/api/auth/register".equals(path) || "/api/register".equals(path))
                && "POST".equals(method)) {
            register(exchange);
        } else if ("/api/auth/login".equals(path) && "POST".equals(method)) {
            login(exchange);
        } else if ("/api/auth/logout".equals(path) && "POST".equals(method)) {
            logout(exchange);
        } else if ("/api/jobs".equals(path) && "GET".equals(method)) {
            listJobs(exchange);
        } else if ("/api/applications".equals(path) && "POST".equals(method)) {
            applyForJob(exchange);
        } else if ("/api/careers".equals(path) && "GET".equals(method)) {
            sendJson(exchange, 200, CAREERS);
        } else if ("/api/resumes/upload".equals(path) && "POST".equals(method)) {
            uploadResume(exchange);
        } else if ("/api/resumes/build".equals(path) && "POST".equals(method)) {
            buildResume(exchange);
        } else if ("/api/mock-interviews/questions".equals(path) && "GET".equals(method)) {
            requireRole(exchange, "student");
            sendJson(exchange, 200, mockInterviewQuestions());
        } else if ("/api/mock-interviews/submit".equals(path) && "POST".equals(method)) {
            submitMockInterview(exchange);
        } else if ("/api/mock-tests".equals(path) && "GET".equals(method)) {
            listMockTests(exchange);
        } else if (path.matches("^/api/mock-tests/[0-9]+/questions$") && "GET".equals(method)) {
            getMockTestQuestions(exchange, path);
        } else if (path.matches("^/api/mock-tests/[0-9]+/submit$") && "POST".equals(method)) {
            submitMockTest(exchange, path);
        } else if ("/api/experiences".equals(path) && "GET".equals(method)) {
            listExperiences(exchange);
        } else if ("/api/experiences".equals(path) && "POST".equals(method)) {
            createExperience(exchange);
        } else if (path.matches("^/api/experiences/[0-9]+/like$") && "POST".equals(method)) {
            likeExperience(exchange, path);
        } else if ("/api/projects".equals(path) && "GET".equals(method)) {
            listProjects(exchange);
        } else if ("/api/projects".equals(path) && "POST".equals(method)) {
            uploadProject(exchange);
        } else if ("/api/roadmaps".equals(path) && "GET".equals(method)) {
            getRoadmap(exchange);
        } else if ("/api/skill-gap".equals(path) && "POST".equals(method)) {
            analyzeSkillGap(exchange);
        } else if ("/api/leaderboard".equals(path) && "GET".equals(method)) {
            getLeaderboard(exchange);
        } else if ("/api/admin/dashboard".equals(path) && "GET".equals(method)) {
            adminDashboard(exchange);
        } else {
            sendJson(exchange, 404, error("API endpoint not found."));
        }
    }

    private static void register(HttpExchange exchange) throws IOException, SQLException {
        Map<String, Object> input = readJsonObject(exchange);
        String fullName = requiredString(input, "full_name", 120);
        String email = requiredString(input, "email", 254).toLowerCase(Locale.ROOT);
        String username = requiredString(input, "username", 50);
        String password = requiredString(input, "password", 256);
        String role = optionalString(input, "role", "student").toLowerCase(Locale.ROOT);
        String education = optionalString(input, "education", "");
        String college = optionalString(input, "college", "");
        Integer graduationYear = optionalInteger(input, "graduation_year");

        if (!email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw new ApiException(400, "Enter a valid email address.");
        }
        if (!username.matches("^[A-Za-z0-9._-]{3,50}$")) {
            throw new ApiException(400, "Username must be 3-50 characters and use letters, numbers, '.', '_' or '-'.");
        }
        if (password.length() < 8) {
            throw new ApiException(400, "Password must contain at least 8 characters.");
        }
        if (!"student".equals(role) && !"expert".equals(role)) {
            throw new ApiException(400, "Registration is available for student or expert accounts only.");
        }
        if (education.length() > 160 || college.length() > 180) {
            throw new ApiException(400, "Education or college value is too long.");
        }
        if (graduationYear != null && (graduationYear < 1950 || graduationYear > 2100)) {
            throw new ApiException(400, "Graduation year must be between 1950 and 2100.");
        }

        String salt = randomToken(16);
        String passwordHash = hashPassword(password, salt);
        long userId;
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO users (full_name, email, username, password_hash, `role`, education, college, graduation_year) "
                             + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                     Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, fullName);
            statement.setString(2, email);
            statement.setString(3, username);
            statement.setString(4, salt + "$" + passwordHash);
            statement.setString(5, role);
            statement.setString(6, education);
            statement.setString(7, college);
            if (graduationYear == null) {
                statement.setNull(8, java.sql.Types.SMALLINT);
            } else {
                statement.setInt(8, graduationYear);
            }
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("User insert did not return an ID.");
                }
                userId = keys.getLong(1);
            }
        } catch (SQLException e) {
            if (isDuplicateKey(e)) {
                throw new ApiException(409, "That email or username is already registered.");
            }
            throw e;
        }

        sendJson(exchange, 201, createSessionResponse(userId, fullName, email, username, role));
    }

    private static void login(HttpExchange exchange) throws IOException, SQLException {
        Map<String, Object> input = readJsonObject(exchange);
        Object identityValue = input.containsKey("username_or_email")
                ? input.get("username_or_email")
                : input.containsKey("username") ? input.get("username") : input.get("email");
        if (!(identityValue instanceof String) || ((String) identityValue).trim().isEmpty()) {
            throw new ApiException(400, "Provide username_or_email, username, or email.");
        }
        String identity = ((String) identityValue).trim();
        if (identity.length() > 254) {
            throw new ApiException(400, "Login identifier is too long.");
        }
        String password = requiredString(input, "password", 256);

        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, full_name, email, username, password_hash, `role` "
                             + "FROM users WHERE username = ? OR email = ? LIMIT 1")) {
            statement.setString(1, identity);
            statement.setString(2, identity.toLowerCase(Locale.ROOT));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next() || !verifyPassword(password, result.getString("password_hash"))) {
                    throw new ApiException(401, "Invalid username/email or password.");
                }
                sendJson(exchange, 200, createSessionResponse(
                        result.getLong("id"),
                        result.getString("full_name"),
                        result.getString("email"),
                        result.getString("username"),
                        result.getString("role")));
            }
        }
    }

    private static Map<String, Object> createSessionResponse(
            long id, String fullName, String email, String username, String role) {
        String token = randomToken(32);
        SESSIONS.put(token, new Session(id, role));
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", id);
        user.put("full_name", fullName);
        user.put("email", email);
        user.put("username", username);
        user.put("role", role);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("token", token);
        response.put("expires_in", SESSION_LIFETIME_MILLIS / 1000);
        response.put("user", user);
        return response;
    }

    private static void logout(HttpExchange exchange) throws IOException {
        String token = bearerToken(exchange);
        if (token != null) {
            SESSIONS.remove(token);
        }
        sendJson(exchange, 200, Map.of("message", "Logged out."));
    }

    private static void listJobs(HttpExchange exchange) throws IOException, SQLException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String title = query.getOrDefault("title", "").trim();
        String location = query.getOrDefault("location", "").trim();
        String sql = "SELECT id, title, company, location, description, required_skills, "
                + "employment_type, is_sample, created_at FROM jobs "
                + "WHERE (? = '' OR title LIKE ?) AND (? = '' OR location LIKE ?) ORDER BY created_at DESC";
        List<Map<String, Object>> jobs = new ArrayList<>();
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, title);
            statement.setString(2, "%" + title + "%");
            statement.setString(3, location);
            statement.setString(4, "%" + location + "%");
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Map<String, Object> job = new LinkedHashMap<>();
                    String jobTitle = result.getString("title");
                    boolean sample = result.getBoolean("is_sample");
                    job.put("id", result.getLong("id"));
                    job.put("title", jobTitle);
                    job.put("display_title", sample ? jobTitle + " (Sample)" : jobTitle);
                    job.put("company", result.getString("company"));
                    job.put("location", result.getString("location"));
                    job.put("description", result.getString("description"));
                    job.put("required_skills", result.getString("required_skills"));
                    job.put("employment_type", result.getString("employment_type"));
                    job.put("is_sample", sample);
                    job.put("created_at", result.getTimestamp("created_at").toString());
                    jobs.add(job);
                }
            }
        }
        sendJson(exchange, 200, jobs);
    }

    private static void applyForJob(HttpExchange exchange) throws IOException, SQLException {
        Session session = requireRole(exchange, "student");
        Map<String, Object> input = readJsonObject(exchange);
        long jobId = requiredLong(input, "job_id");
        String coverLetter = optionalString(input, "cover_letter", "");
        Long resumeId = optionalLong(input, "resume_id");
        if (coverLetter.length() > 10000) {
            throw new ApiException(400, "Cover letter must be 10,000 characters or fewer.");
        }

        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try {
                if (!exists(connection, "SELECT id FROM jobs WHERE id = ?", jobId)) {
                    throw new ApiException(404, "Job not found.");
                }
                if (resumeId != null && !ownsResume(connection, session.userId, resumeId)) {
                    throw new ApiException(404, "Resume not found for this account.");
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO job_applications (user_id, job_id, resume_id, cover_letter) VALUES (?, ?, ?, ?) ",
                        Statement.RETURN_GENERATED_KEYS)) {
                    statement.setLong(1, session.userId);
                    statement.setLong(2, jobId);
                    if (resumeId == null) {
                        statement.setNull(3, java.sql.Types.BIGINT);
                    } else {
                        statement.setLong(3, resumeId);
                    }
                    if (coverLetter.isEmpty()) {
                        statement.setNull(4, java.sql.Types.VARCHAR);
                    } else {
                        statement.setString(4, coverLetter);
                    }
                    statement.executeUpdate();
                    try (ResultSet keys = statement.getGeneratedKeys()) {
                        if (!keys.next()) {
                            throw new SQLException("Application insert did not return an ID.");
                        }
                        connection.commit();
                        sendJson(exchange, 201, Map.of(
                                "id", keys.getLong(1),
                                "job_id", jobId,
                                "status", "Applied",
                                "message", "Application submitted."));
                    }
                }
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                if (e instanceof SQLException && isDuplicateKey((SQLException) e)) {
                    throw new ApiException(409, "You have already applied for this job.");
                }
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        }
    }

    private static void uploadResume(HttpExchange exchange) throws IOException, SQLException {
        Session session = requireRole(exchange, "student");
        Map<String, Object> input = readJsonObject(exchange);
        String originalName = safeOriginalFilename(requiredString(input, "filename", 255));
        if (!originalName.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new ApiException(400, "Upload a PDF resume.");
        }
        byte[] pdf = decodeUpload(input, "data_base64");
        String extractedText;
        try (PDDocument document = Loader.loadPDF(pdf)) {
            extractedText = new PDFTextStripper().getText(document);
        } catch (IOException e) {
            throw new ApiException(400, "The uploaded file is not a readable PDF.");
        }
        Map<String, Object> analysis = analyzeResume(extractedText);
        Map<String, Object> saved = saveResume(session.userId, originalName, pdf, analysis);
        saved.putAll(analysis);
        saved.put("analysis", analysis);
        saved.put("notice", "This is an application-defined resume quality estimate, not an official ATS score or hiring guarantee.");
        sendJson(exchange, 201, saved);
    }

    private static void buildResume(HttpExchange exchange) throws IOException, SQLException {
        Session session = requireRole(exchange, "student");
        Map<String, Object> input = readJsonObject(exchange);
        String fullName = requiredString(input, "full_name", 120);
        String skills = requiredString(input, "skills", 4000);
        String education = requiredString(input, "education", 4000);
        String projects = requiredString(input, "projects", 8000);
        String resumeText = fullName + "\nSkills\n" + skills + "\nEducation\n" + education
                + "\nProjects\n" + projects;
        Map<String, Object> analysis = analyzeResume(resumeText);
        byte[] pdf = createResumePdf(fullName, skills, education, projects);
        String filename = "CareerPath-Resume-" + randomToken(9) + ".pdf";
        Path storedFile = saveUpload("resumes", filename, pdf);
        try (Connection connection = DB.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement build = connection.prepareStatement(
                    "INSERT INTO resume_builds (user_id, full_name, skills, education, projects) VALUES (?, ?, ?, ?, ?)");
                 PreparedStatement resume = connection.prepareStatement(
                    "INSERT INTO resumes (user_id, original_filename, file_path, score, analysis_json) VALUES (?, ?, ?, ?, ?)")) {
                build.setLong(1, session.userId);
                build.setString(2, fullName);
                build.setString(3, skills);
                build.setString(4, education);
                build.setString(5, projects);
                build.executeUpdate();

                resume.setLong(1, session.userId);
                resume.setString(2, "CareerPath-Resume.pdf");
                resume.setString(3, storedFile.toString());
                resume.setInt(4, ((Number) analysis.get("score")).intValue());
                resume.setString(5, Json.stringify(analysis));
                resume.executeUpdate();
                connection.commit();
            } catch (SQLException e) {
                connection.rollback();
                Files.deleteIfExists(storedFile);
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            Files.deleteIfExists(storedFile);
            throw e;
        }
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"CareerPath-Resume.pdf\"");
        sendBinary(exchange, 200, "application/pdf", pdf);
    }

    private static Map<String, Object> saveResume(
            long userId, String originalName, byte[] pdf, Map<String, Object> analysis)
            throws SQLException, IOException {
        String storedName = randomToken(18) + ".pdf";
        Path storedFile = saveUpload("resumes", storedName, pdf);
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO resumes (user_id, original_filename, file_path, score, analysis_json) VALUES (?, ?, ?, ?, ?)",
                     Statement.RETURN_GENERATED_KEYS)) {
            statement.setLong(1, userId);
            statement.setString(2, originalName);
            statement.setString(3, storedFile.toString());
            statement.setInt(4, ((Number) analysis.get("score")).intValue());
            statement.setString(5, Json.stringify(analysis));
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("Resume insert did not return an ID.");
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("id", keys.getLong(1));
                response.put("score", analysis.get("score"));
                return response;
            }
        } catch (SQLException e) {
            Files.deleteIfExists(storedFile);
            throw e;
        }
    }

    private static Map<String, Object> analyzeResume(String text) {
        String normalized = text == null ? "" : text.toLowerCase(Locale.ROOT);
        Map<String, Integer> categories = new LinkedHashMap<>();
        categories.put("Education", containsAny(normalized, "education", "university", "college", "bachelor", "degree", "b.tech", "bsc") ? 100 : 15);
        int skillCount = countMatches(normalized, "java", "python", "javascript", "typescript", "html", "css", "sql",
                "react", "spring", "mysql", "git", "aws", "linux", "c++", "excel");
        categories.put("Skills", Math.min(100, skillCount * 20));
        categories.put("Projects", containsAny(normalized, "project", "built", "developed", "implemented") ? 100 : 10);
        categories.put("Experience", containsAny(normalized, "experience", "intern", "employment", "work history") ? 100 : 15);
        categories.put("Certifications", containsAny(normalized, "certification", "certified", "certificate") ? 100 : 10);
        categories.put("Formatting", text != null && text.length() > 350 && text.split("\\R").length >= 5 ? 90 : 45);
        int keywordCount = countMatches(normalized, "results", "team", "leadership", "communication", "agile", "analysis",
                "testing", "design", "customer", "performance", "responsible");
        categories.put("Keywords", Math.min(100, keywordCount * 20));

        int[] weights = {15, 20, 20, 15, 10, 10, 10};
        int score = 0;
        List<Map<String, Object>> breakdown = new ArrayList<>();
        List<String> strengths = new ArrayList<>();
        List<String> tips = new ArrayList<>();
        int index = 0;
        for (Map.Entry<String, Integer> category : categories.entrySet()) {
            int percentage = category.getValue();
            score += Math.round(percentage * weights[index] / 100.0f);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("category", category.getKey());
            detail.put("percentage", percentage);
            detail.put("weight", weights[index]);
            breakdown.add(detail);
            if (percentage >= 80) {
                strengths.add(category.getKey());
            } else {
                tips.add(resumeTip(category.getKey()));
            }
            index++;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("score", Math.min(100, score));
        result.put("breakdown", breakdown);
        result.put("strengths", strengths);
        result.put("improvement_tips", tips);
        result.put("target", "To work toward 90%+, strengthen the lowest categories with specific, truthful evidence and measurable outcomes.");
        return result;
    }

    private static String resumeTip(String category) {
        switch (category) {
            case "Education": return "Add your qualification, institution, and graduation year.";
            case "Skills": return "List role-relevant technical skills and tools you can demonstrate.";
            case "Projects": return "Describe projects, your contribution, technologies, and measurable results.";
            case "Experience": return "Add internships, work experience, or relevant volunteering with outcomes.";
            case "Certifications": return "Include relevant certifications with issuer and completion date.";
            case "Formatting": return "Use clear section headings, concise bullet points, and consistent spacing.";
            default: return "Use relevant role keywords naturally and support them with concrete examples.";
        }
    }

    private static List<Map<String, Object>> mockInterviewQuestions() {
        String[] questions = {
                "Tell me about yourself and the work you are proudest of.",
                "Describe a challenging project and how you approached it.",
                "Tell me about a time you received feedback and what you changed.",
                "Why are you interested in this role, and what would you bring to it?",
                "What skill are you developing next, and how are you practicing it?"
        };
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < questions.length; i++) {
            result.add(Map.of("id", i + 1, "question", questions[i]));
        }
        return result;
    }

    private static void submitMockInterview(HttpExchange exchange) throws IOException, SQLException {
        Session session = requireRole(exchange, "student");
        Map<String, Object> input = readJsonObject(exchange);
        Object answersValue = input.get("answers");
        if (!(answersValue instanceof Map)) throw new ApiException(400, "Answers must be an object.");
        @SuppressWarnings("unchecked")
        Map<String, Object> answers = (Map<String, Object>) answersValue;
        List<Map<String, Object>> feedback = new ArrayList<>();
        int total = 0;
        int answered = 0;
        for (Map<String, Object> question : mockInterviewQuestions()) {
            String id = String.valueOf(question.get("id"));
            Object value = answers.get(id);
            String answer = value instanceof String ? ((String) value).trim() : "";
            int score = Math.min(100, (answer.length() >= 80 ? 35 : answer.length() >= 30 ? 20 : 0)
                    + (containsAny(answer.toLowerCase(Locale.ROOT), "result", "learn", "team", "challenge", "because") ? 30 : 0)
                    + (answer.length() >= 180 ? 20 : 0)
                    + (answer.length() >= 30 ? 15 : 0));
            if (!answer.isEmpty()) answered++;
            total += score;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("question", question.get("question"));
            item.put("score", score);
            item.put("feedback", interviewFeedback(answer, score));
            feedback.add(item);
        }
        int overall = Math.round(total / (float) mockInterviewQuestions().size());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("score", overall);
        result.put("answered", answered);
        result.put("total_questions", mockInterviewQuestions().size());
        result.put("feedback", feedback);
        result.put("notice", "Practice feedback is generated from answer structure and detail; it is not an external AI assessment.");
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO mock_interview_results (user_id, answers_json, feedback_json) VALUES (?, ?, ?)")) {
            statement.setLong(1, session.userId);
            statement.setString(2, Json.stringify(answers));
            statement.setString(3, Json.stringify(result));
            statement.executeUpdate();
        }
        sendJson(exchange, 200, result);
    }

    private static String interviewFeedback(String answer, int score) {
        if (answer.isEmpty()) return "Try a concise answer using a specific example.";
        if (score >= 75) return "Good detail. Keep the answer focused on your role, actions, and measurable outcome.";
        if (answer.length() < 80) return "Add context and a specific example. Explain what you did and what changed.";
        return "Add a clear outcome or lesson learned, and connect it to the role.";
    }

    private static void listMockTests(HttpExchange exchange) throws IOException, SQLException {
        requireRole(exchange, "student");
        List<Map<String, Object>> tests = new ArrayList<>();
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT t.id, t.title, t.category, t.duration_minutes, COUNT(q.id) AS question_count "
                             + "FROM mock_tests t LEFT JOIN questions q ON q.mock_test_id = t.id "
                             + "WHERE t.is_active = TRUE GROUP BY t.id ORDER BY t.category, t.title");
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", result.getLong("id"));
                item.put("title", result.getString("title"));
                item.put("category", result.getString("category"));
                item.put("duration_minutes", result.getInt("duration_minutes"));
                item.put("question_count", result.getInt("question_count"));
                tests.add(item);
            }
        }
        sendJson(exchange, 200, tests);
    }

    private static void getMockTestQuestions(HttpExchange exchange, String path) throws IOException, SQLException {
        requireRole(exchange, "student");
        long testId = pathId(path, 3);
        List<Map<String, Object>> questions = new ArrayList<>();
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, question_text, option_a, option_b, option_c, option_d "
                             + "FROM questions WHERE mock_test_id = ? ORDER BY id")) {
            statement.setLong(1, testId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Map<String, Object> question = new LinkedHashMap<>();
                    question.put("id", result.getLong("id"));
                    question.put("question", result.getString("question_text"));
                    question.put("options", List.of(
                            result.getString("option_a"), result.getString("option_b"),
                            result.getString("option_c"), result.getString("option_d")));
                    questions.add(question);
                }
            }
        }
        if (questions.isEmpty()) throw new ApiException(404, "This test has no questions.");
        sendJson(exchange, 200, questions);
    }

    private static void submitMockTest(HttpExchange exchange, String path) throws IOException, SQLException {
        Session session = requireRole(exchange, "student");
        long testId = pathId(path, 3);
        Map<String, Object> input = readJsonObject(exchange);
        Object answersValue = input.get("answers");
        if (!(answersValue instanceof Map)) throw new ApiException(400, "Answers must be an object.");
        @SuppressWarnings("unchecked")
        Map<String, Object> answers = (Map<String, Object>) answersValue;
        int total = 0;
        int correct = 0;
        try (Connection connection = DB.getConnection();
             PreparedStatement questions = connection.prepareStatement(
                     "SELECT id, correct_option, explanation FROM questions WHERE mock_test_id = ? ORDER BY id")) {
            questions.setLong(1, testId);
            try (ResultSet result = questions.executeQuery()) {
                while (result.next()) {
                    total++;
                    Object selected = answers.get(String.valueOf(result.getLong("id")));
                    if (selected instanceof String
                            && result.getString("correct_option").equalsIgnoreCase(((String) selected).trim())) {
                        correct++;
                    }
                }
            }
            if (total == 0) throw new ApiException(404, "Test not found or it has no questions.");
            int marks = Math.round(correct * 100.0f / total);
            try (PreparedStatement save = connection.prepareStatement(
                    "INSERT INTO mock_test_results (user_id, mock_test_id, marks, total_questions, correct_answers, answers_json) "
                            + "VALUES (?, ?, ?, ?, ?, ?)")) {
                save.setLong(1, session.userId);
                save.setLong(2, testId);
                save.setInt(3, marks);
                save.setInt(4, total);
                save.setInt(5, correct);
                save.setString(6, Json.stringify(answers));
                save.executeUpdate();
            }
            List<Map<String, Object>> review = new ArrayList<>();
            try (PreparedStatement explanation = connection.prepareStatement(
                    "SELECT id, correct_option, explanation FROM questions WHERE mock_test_id = ? ORDER BY id")) {
                explanation.setLong(1, testId);
                try (ResultSet result = explanation.executeQuery()) {
                    while (result.next()) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("question_id", result.getLong("id"));
                        item.put("correct_answer", result.getString("correct_option"));
                        item.put("your_answer", answers.get(String.valueOf(result.getLong("id"))));
                        item.put("correct", result.getString("correct_option").equalsIgnoreCase(
                                String.valueOf(answers.getOrDefault(String.valueOf(result.getLong("id")), ""))));
                        item.put("explanation", result.getString("explanation"));
                        review.add(item);
                    }
                }
            }
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("marks", marks);
            response.put("correct_answers", correct);
            response.put("total_questions", total);
            response.put("review", review);
            sendJson(exchange, 200, response);
        }
    }

    private static void listExperiences(HttpExchange exchange) throws IOException, SQLException {
        List<Map<String, Object>> posts = new ArrayList<>();
        String token = bearerToken(exchange);
        Session viewer = token == null ? null : SESSIONS.get(token);
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT p.id, p.user_id, p.title, p.interview_role, p.company, p.content, p.created_at, "
                             + "u.full_name, u.graduation_year, "
                             + "(SELECT COUNT(*) FROM experience_likes l WHERE l.post_id = p.id) AS like_count "
                             + "FROM experience_posts p JOIN users u ON u.id = p.user_id "
                             + "ORDER BY p.created_at DESC LIMIT 100")) {
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    long postId = result.getLong("id");
                    Map<String, Object> post = new LinkedHashMap<>();
                    post.put("id", postId);
                    post.put("author", result.getString("full_name"));
                    int year = result.getInt("graduation_year");
                    post.put("author_type", !result.wasNull() && year < java.time.Year.now().getValue() ? "Alumni" : "Student");
                    post.put("title", result.getString("title"));
                    post.put("interview_role", result.getString("interview_role"));
                    post.put("company", result.getString("company"));
                    post.put("content", result.getString("content"));
                    post.put("like_count", result.getInt("like_count"));
                    post.put("liked_by_me", viewer != null && experienceLiked(connection, postId, viewer.userId));
                    post.put("created_at", result.getTimestamp("created_at").toString());
                    posts.add(post);
                }
            }
        }
        sendJson(exchange, 200, posts);
    }

    private static void createExperience(HttpExchange exchange) throws IOException, SQLException {
        Session session = requireRole(exchange, "student");
        Map<String, Object> input = readJsonObject(exchange);
        String title = requiredString(input, "title", 200);
        String role = requiredString(input, "interview_role", 160);
        String company = optionalString(input, "company", "");
        String content = requiredString(input, "content", 8000);
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO experience_posts (user_id, title, interview_role, company, content) VALUES (?, ?, ?, ?, ?)")) {
            statement.setLong(1, session.userId);
            statement.setString(2, title);
            statement.setString(3, role);
            statement.setString(4, company);
            statement.setString(5, content);
            statement.executeUpdate();
        }
        sendJson(exchange, 201, Map.of("message", "Interview experience published."));
    }

    private static void likeExperience(HttpExchange exchange, String path) throws IOException, SQLException {
        Session session = requireRole(exchange, "student");
        long postId = pathId(path, 3);
        try (Connection connection = DB.getConnection()) {
            if (!exists(connection, "SELECT id FROM experience_posts WHERE id = ?", postId)) {
                throw new ApiException(404, "Experience post not found.");
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT IGNORE INTO experience_likes (post_id, user_id) VALUES (?, ?)")) {
                statement.setLong(1, postId);
                statement.setLong(2, session.userId);
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT COUNT(*) FROM experience_likes WHERE post_id = ?")) {
                statement.setLong(1, postId);
                try (ResultSet result = statement.executeQuery()) {
                    result.next();
                    sendJson(exchange, 200, Map.of("liked", true, "like_count", result.getInt(1)));
                }
            }
        }
    }

    private static boolean experienceLiked(Connection connection, long postId, long userId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM experience_likes WHERE post_id = ? AND user_id = ?")) {
            statement.setLong(1, postId);
            statement.setLong(2, userId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static void uploadProject(HttpExchange exchange) throws IOException, SQLException {
        Session session = requireRole(exchange, "student");
        Map<String, Object> input = readJsonObject(exchange);
        String title = requiredString(input, "title", 180);
        String description = requiredString(input, "description", 5000);
        String originalName = safeOriginalFilename(requiredString(input, "filename", 255));
        String lowerName = originalName.toLowerCase(Locale.ROOT);
        if (!lowerName.matches(".*\\.(zip|pdf|txt|java|js|py|html|css)$")) {
            throw new ApiException(400, "Project files must be ZIP, PDF, TXT, JavaScript, Python, HTML, or CSS.");
        }
        byte[] data = decodeUpload(input, "data_base64");
        List<String> ideas = projectImprovementIdeas(description, lowerName);
        String storedName = randomToken(18) + extensionOf(lowerName);
        Path storedFile = saveUpload("projects", storedName, data);
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO project_uploads (user_id, title, description, original_filename, file_path, improvement_ideas) "
                             + "VALUES (?, ?, ?, ?, ?, ?)")) {
            statement.setLong(1, session.userId);
            statement.setString(2, title);
            statement.setString(3, description);
            statement.setString(4, originalName);
            statement.setString(5, storedFile.toString());
            statement.setString(6, Json.stringify(ideas));
            statement.executeUpdate();
        } catch (SQLException e) {
            Files.deleteIfExists(storedFile);
            throw e;
        }
        sendJson(exchange, 201, Map.of("message", "Project uploaded.", "improvement_ideas", ideas));
    }

    private static List<String> projectImprovementIdeas(String description, String filename) {
        String text = description.toLowerCase(Locale.ROOT);
        List<String> ideas = new ArrayList<>();
        if (!containsAny(text, "readme", "documentation", "setup")) ideas.add("Add a README with setup steps, features, and a short demo.");
        if (!containsAny(text, "test", "testing")) ideas.add("Add automated tests for the core user flows and edge cases.");
        if (!containsAny(text, "responsive", "accessibility", "security", "performance")) {
            ideas.add("Review accessibility, responsive behavior, security, and performance.");
        }
        if (filename.endsWith(".zip")) ideas.add("Include a small architecture overview and keep secrets out of the archive.");
        else ideas.add("Add screenshots or a live demo link so reviewers can quickly understand the result.");
        return ideas;
    }

    private static void listProjects(HttpExchange exchange) throws IOException, SQLException {
        Session session = requireRole(exchange, "student");
        List<Map<String, Object>> projects = new ArrayList<>();
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, title, description, original_filename, improvement_ideas, created_at "
                             + "FROM project_uploads WHERE user_id = ? ORDER BY created_at DESC")) {
            statement.setLong(1, session.userId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Map<String, Object> project = new LinkedHashMap<>();
                    project.put("id", result.getLong("id"));
                    project.put("title", result.getString("title"));
                    project.put("description", result.getString("description"));
                    project.put("filename", result.getString("original_filename"));
                    project.put("improvement_ideas", parseStoredJson(result.getString("improvement_ideas")));
                    project.put("created_at", result.getTimestamp("created_at").toString());
                    projects.add(project);
                }
            }
        }
        sendJson(exchange, 200, projects);
    }

    private static void getRoadmap(HttpExchange exchange) throws IOException {
        String stage = parseQuery(exchange.getRequestURI().getRawQuery()).getOrDefault("stage", "College");
        Map<String, List<String>> roadmaps = new LinkedHashMap<>();
        roadmaps.put("10th", List.of("Explore interests and strengths.", "Choose a 12th-grade stream aligned with your interests.", "Build communication and digital-literacy basics.", "Try small clubs, projects, and career conversations."));
        roadmaps.put("12th", List.of("Compare degree, diploma, and vocational options.", "Select a field based on interest, strengths, and practical constraints.", "Build foundational digital and communication skills.", "Create a learning plan and apply to suitable programs."));
        roadmaps.put("College", List.of("Choose one target role to explore.", "Map its required skills to your coursework.", "Build 2–3 demonstrable projects and seek internships.", "Practice interviews and refine your resume.", "Track applications and ask for feedback."));
        roadmaps.put("Job Seeker", List.of("Choose a focused role and shortlist target industries.", "Tailor your resume with truthful, measurable examples.", "Close the most important skill gaps with projects.", "Practice interviews and request feedback.", "Apply consistently and review results weekly."));
        if (!roadmaps.containsKey(stage)) throw new ApiException(400, "Choose 10th, 12th, College, or Job Seeker.");
        sendJson(exchange, 200, Map.of("stage", stage, "steps", roadmaps.get(stage)));
    }

    private static void analyzeSkillGap(HttpExchange exchange) throws IOException {
        Map<String, Object> input = readJsonObject(exchange);
        String goal = requiredString(input, "career_goal", 120);
        List<String> current = stringList(input.get("skills"), "skills", 100);
        Map<String, Object> career = null;
        for (Map<String, Object> item : CAREERS) {
            if (goal.equalsIgnoreCase(String.valueOf(item.get("title")))) {
                career = item;
                break;
            }
        }
        if (career == null) throw new ApiException(400, "Select a career from the CareerPath list.");
        List<String> have = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String required : String.valueOf(career.get("required_skills")).split(",")) {
            String skill = required.trim();
            String normalizedRequirement = normalizeSkill(skill);
            boolean matched = current.stream().anyMatch(value ->
                    normalizeSkill(value).equals(normalizedRequirement));
            (matched ? have : missing).add(skill);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("career_goal", goal);
        result.put("skills_you_have", have);
        result.put("missing_skills", missing);
        result.put("suggestion", missing.isEmpty()
                ? "You listed all the baseline skills. Add projects that demonstrate them."
                : "Prioritize one missing skill at a time and demonstrate it with a small project.");
        sendJson(exchange, 200, result);
    }

    private static void getLeaderboard(HttpExchange exchange) throws IOException, SQLException {
        List<Map<String, Object>> leaders = new ArrayList<>();
        String sql = "SELECT u.id, u.full_name, u.college, "
                + "COALESCE((SELECT MAX(r.score) FROM resumes r WHERE r.user_id = u.id), 0) AS resume_score, "
                + "COALESCE((SELECT MAX(m.marks) FROM mock_test_results m WHERE m.user_id = u.id), 0) AS test_marks "
                + "FROM users u WHERE u.`role` = 'student' "
                + "ORDER BY (resume_score + test_marks) DESC, u.full_name LIMIT 50";
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            int rank = 0;
            while (result.next()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("rank", ++rank);
                item.put("student", result.getString("full_name"));
                item.put("college", result.getString("college"));
                item.put("resume_score", result.getInt("resume_score"));
                item.put("test_marks", result.getInt("test_marks"));
                item.put("overall_score", Math.round((result.getInt("resume_score") + result.getInt("test_marks")) / 2.0f));
                leaders.add(item);
            }
        }
        sendJson(exchange, 200, leaders);
    }

    private static void adminDashboard(HttpExchange exchange) throws IOException, SQLException {
        requireRole(exchange, "admin");
        Map<String, Object> response = new LinkedHashMap<>();
        try (Connection connection = DB.getConnection()) {
            response.put("total_students", scalarCount(connection,
                    "SELECT COUNT(*) FROM users WHERE `role` = 'student'"));
            response.put("total_jobs", scalarCount(connection, "SELECT COUNT(*) FROM jobs"));
            response.put("total_applications", scalarCount(connection, "SELECT COUNT(*) FROM job_applications"));
            List<Map<String, Object>> students = new ArrayList<>();
            String sql = "SELECT u.id, u.full_name, u.email, u.username, u.education, u.college, "
                    + "u.graduation_year, u.created_at, "
                    + "COALESCE((SELECT MAX(r.score) FROM resumes r WHERE r.user_id = u.id), 0) AS resume_score, "
                    + "COALESCE((SELECT MAX(t.marks) FROM mock_test_results t WHERE t.user_id = u.id), 0) AS test_marks "
                    + "FROM users u WHERE u.`role` = 'student' ORDER BY u.created_at DESC";
            try (PreparedStatement statement = connection.prepareStatement(sql);
                 ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    Map<String, Object> student = new LinkedHashMap<>();
                    student.put("id", result.getLong("id"));
                    student.put("full_name", result.getString("full_name"));
                    student.put("email", result.getString("email"));
                    student.put("username", result.getString("username"));
                    student.put("education", result.getString("education"));
                    student.put("college", result.getString("college"));
                    student.put("graduation_year", result.getObject("graduation_year"));
                    student.put("resume_score", result.getInt("resume_score"));
                    student.put("test_marks", result.getInt("test_marks"));
                    student.put("created_at", result.getTimestamp("created_at").toString());
                    students.add(student);
                }
            }
            response.put("students", students);
        }
        sendJson(exchange, 200, response);
    }

    private static int scalarCount(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
        }
    }

    private static List<String> stringList(Object value, String field, int maxItems) {
        if (value == null) return List.of();
        List<String> items = new ArrayList<>();
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                if (!(item instanceof String)) throw new ApiException(400, "Every " + field + " entry must be text.");
                if (!((String) item).trim().isEmpty()) items.add(((String) item).trim());
            }
        } else if (value instanceof String) {
            for (String item : ((String) value).split(",")) {
                if (!item.trim().isEmpty()) items.add(item.trim());
            }
        } else {
            throw new ApiException(400, "Field '" + field + "' must be a comma-separated string or list.");
        }
        if (items.size() > maxItems) throw new ApiException(400, "Too many " + field + " entries.");
        return items;
    }

    private static long pathId(String path, int segmentIndex) {
        String[] segments = path.split("/");
        if (segmentIndex >= segments.length) throw new ApiException(400, "Invalid resource ID.");
        try {
            long id = Long.parseLong(segments[segmentIndex]);
            if (id < 1) throw new NumberFormatException();
            return id;
        } catch (NumberFormatException e) {
            throw new ApiException(400, "Invalid resource ID.");
        }
    }

    private static byte[] decodeUpload(Map<String, Object> input, String key) {
        String encoded = requiredString(input, key, MAX_REQUEST_BYTES);
        try {
            byte[] data = Base64.getDecoder().decode(encoded);
            if (data.length == 0 || data.length > MAX_UPLOAD_BYTES) {
                throw new ApiException(413, "Uploaded files must be smaller than 4 MB.");
            }
            return data;
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "The uploaded file data is invalid.");
        }
    }

    private static void createAdminAccount() {
        Console console = System.console();
        if (console == null) {
            System.err.println("Run this command from a terminal so the admin password can be entered securely.");
            System.exit(1);
            return;
        }
        String fullName = console.readLine("Admin full name: ").trim();
        String email = console.readLine("Admin email: ").trim().toLowerCase(Locale.ROOT);
        String username = console.readLine("Admin username: ").trim();
        char[] passwordChars = console.readPassword("Admin password (8+ characters): ");
        if (passwordChars == null) {
            System.err.println("Could not read the admin password.");
            System.exit(1);
            return;
        }
        String password = new String(passwordChars);
        java.util.Arrays.fill(passwordChars, '\0');
        if (fullName.isEmpty() || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
                || !username.matches("^[A-Za-z0-9._-]{3,50}$") || password.length() < 8) {
            System.err.println("Provide a valid name, email, username, and password.");
            System.exit(1);
            return;
        }
        String salt = randomToken(16);
        try (Connection connection = DB.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO users (full_name, email, username, password_hash, `role`) "
                             + "VALUES (?, ?, ?, ?, 'admin')")) {
            statement.setString(1, fullName);
            statement.setString(2, email);
            statement.setString(3, username);
            statement.setString(4, salt + "$" + hashPassword(password, salt));
            statement.executeUpdate();
            System.out.println("Admin account created. Sign in with the username or email.");
        } catch (SQLException e) {
            if (isDuplicateKey(e)) {
                System.err.println("That email or username already exists.");
            } else {
                System.err.println(databaseErrorMessage(e));
                e.printStackTrace(System.err);
            }
            System.exit(1);
        }
    }

    private static String safeOriginalFilename(String name) {
        String normalized = name.replace('\\', '/');
        normalized = normalized.substring(normalized.lastIndexOf('/') + 1);
        if (normalized.isBlank() || normalized.length() > 255 || normalized.contains("..")) {
            throw new ApiException(400, "Invalid uploaded filename.");
        }
        return normalized;
    }

    private static String extensionOf(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot >= 0 ? filename.substring(dot) : "";
    }

    private static Path saveUpload(String category, String filename, byte[] bytes) throws IOException {
        Path root = Paths.get(System.getProperty("careerpath.uploadDir", "uploads"))
                .toAbsolutePath().normalize();
        Path directory = root.resolve(category).normalize();
        if (!directory.startsWith(root)) throw new IOException("Invalid upload directory.");
        Files.createDirectories(directory);
        Path file = directory.resolve(filename).normalize();
        if (!file.startsWith(directory)) throw new IOException("Invalid upload filename.");
        Files.write(file, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        return file;
    }

    private static int countMatches(String text, String... words) {
        int count = 0;
        for (String word : words) if (text.contains(word)) count++;
        return count;
    }

    private static boolean containsAny(String text, String... words) {
        for (String word : words) if (text.contains(word)) return true;
        return false;
    }

    private static Object parseStoredJson(String json) {
        try {
            return new JsonParser(json).parse();
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Stored project improvement ideas are invalid.", e);
        }
    }

    private static byte[] createResumePdf(String fullName, String skills, String education, String projects)
            throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add(fullName);
        lines.add("CAREERPATH RESUME");
        lines.add("");
        addPdfSection(lines, "SKILLS", skills);
        addPdfSection(lines, "EDUCATION", education);
        addPdfSection(lines, "PROJECTS", projects);
        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            PDPageContentStream stream = new PDPageContentStream(document, page);
            float y = 770;
            try {
                for (int i = 0; i < lines.size(); i++) {
                    if (y < 55) {
                        stream.close();
                        page = new PDPage();
                        document.addPage(page);
                        stream = new PDPageContentStream(document, page);
                        y = 770;
                    }
                    boolean heading = i == 0 || lines.get(i).startsWith("SKILLS")
                            || lines.get(i).startsWith("EDUCATION") || lines.get(i).startsWith("PROJECTS");
                    stream.beginText();
                    stream.setFont(heading
                                    ? new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD)
                                    : new PDType1Font(Standard14Fonts.FontName.HELVETICA),
                            i == 0 ? 20 : heading ? 12 : 10);
                    stream.newLineAtOffset(55, y);
                    stream.showText(pdfSafe(lines.get(i)));
                    stream.endText();
                    y -= i == 0 ? 34 : 18;
                }
            } finally {
                stream.close();
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private static void addPdfSection(List<String> lines, String heading, String body) {
        lines.add(heading);
        for (String paragraph : body.split("\\R")) {
            String remaining = paragraph.trim();
            while (remaining.length() > 90) {
                int split = remaining.lastIndexOf(' ', 90);
                if (split < 1) split = 90;
                lines.add(remaining.substring(0, split));
                remaining = remaining.substring(split).trim();
            }
            if (!remaining.isEmpty()) lines.add(remaining);
        }
        lines.add("");
    }

    private static String pdfSafe(String text) {
        return text.replaceAll("[^\\x20-\\x7E]", "?");
    }

    private static void sendBinary(HttpExchange exchange, int status, String contentType, byte[] bytes)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static boolean ownsResume(Connection connection, long userId, long resumeId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id FROM resumes WHERE id = ? AND user_id = ?")) {
            statement.setLong(1, resumeId);
            statement.setLong(2, userId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static boolean exists(Connection connection, String sql, long id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, id);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static Session requireRole(HttpExchange exchange, String requiredRole) {
        String token = bearerToken(exchange);
        Session session = token == null ? null : SESSIONS.get(token);
        if (session != null && System.currentTimeMillis() >= session.expiresAt) {
            SESSIONS.remove(token, session);
            session = null;
        }
        if (session == null) {
            throw new ApiException(401, "Authentication required. Sign in and send an Authorization: Bearer token header.");
        }
        if (!requiredRole.equals(session.role)) {
            throw new ApiException(403, "This action is not allowed for your account role.");
        }
        return session;
    }

    private static String bearerToken(HttpExchange exchange) {
        String value = exchange.getRequestHeaders().getFirst("Authorization");
        if (value == null || !value.startsWith("Bearer ")) {
            return null;
        }
        return value.substring(7).trim();
    }

    private static void serveStatic(HttpExchange exchange, String method, String requestPath) throws IOException {
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            exchange.getResponseHeaders().set("Allow", "GET, HEAD");
            sendJson(exchange, 405, error("Method not allowed."));
            return;
        }
        String decodedPath = URLDecoder.decode(requestPath, StandardCharsets.UTF_8);
        if (decodedPath.equals("/")) {
            decodedPath = "/index.html";
        }
        Path file = PUBLIC_ROOT.resolve(decodedPath.substring(1)).normalize();
        if (!file.startsWith(PUBLIC_ROOT)) {
            sendJson(exchange, 403, error("Forbidden."));
            return;
        }
        if (!Files.isRegularFile(file)) {
            sendJson(exchange, 404, error("File not found."));
            return;
        }
        String contentType = contentType(file);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        long length = Files.size(file);
        if ("HEAD".equals(method)) {
            exchange.sendResponseHeaders(200, -1);
            return;
        }
        exchange.sendResponseHeaders(200, length);
        try (OutputStream output = exchange.getResponseBody()) {
            Files.copy(file, output);
        }
    }

    private static String contentType(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".html")) return "text/html; charset=utf-8";
        if (name.endsWith(".css")) return "text/css; charset=utf-8";
        if (name.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (name.endsWith(".json")) return "application/json; charset=utf-8";
        if (name.endsWith(".svg")) return "image/svg+xml";
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".jpg") || name.endsWith(".jpeg")) return "image/jpeg";
        if (name.endsWith(".ico")) return "image/x-icon";
        return "application/octet-stream";
    }

    private static Map<String, Object> readJsonObject(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.toLowerCase(Locale.ROOT).startsWith("application/json")) {
            throw new ApiException(415, "Content-Type must be application/json.");
        }
        byte[] bytes;
        try (InputStream input = exchange.getRequestBody();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_REQUEST_BYTES) {
                    throw new ApiException(413, "Request body is too large.");
                }
                output.write(buffer, 0, count);
            }
            bytes = output.toByteArray();
        }
        Object parsed;
        try {
            parsed = new JsonParser(new String(bytes, StandardCharsets.UTF_8)).parse();
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "Request body contains invalid JSON.");
        }
        if (!(parsed instanceof Map)) {
            throw new ApiException(400, "JSON request body must be an object.");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> object = (Map<String, Object>) parsed;
        return object;
    }

    private static String requiredString(Map<String, Object> input, String key, int maxLength) {
        Object value = input.get(key);
        if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
            throw new ApiException(400, "Field '" + key + "' is required.");
        }
        String text = ((String) value).trim();
        if (text.length() > maxLength) {
            throw new ApiException(400, "Field '" + key + "' is too long.");
        }
        return text;
    }

    private static String optionalString(Map<String, Object> input, String key, String defaultValue) {
        Object value = input.get(key);
        if (value == null) return defaultValue;
        if (!(value instanceof String)) {
            throw new ApiException(400, "Field '" + key + "' must be a string.");
        }
        return ((String) value).trim();
    }

    private static Integer optionalInteger(Map<String, Object> input, String key) {
        Object value = input.get(key);
        if (value == null || "".equals(value)) return null;
        if (!(value instanceof Number)) {
            throw new ApiException(400, "Field '" + key + "' must be a number.");
        }
        double number = ((Number) value).doubleValue();
        if (number != Math.rint(number) || number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw new ApiException(400, "Field '" + key + "' must be a whole number.");
        }
        return (int) number;
    }

    private static long requiredLong(Map<String, Object> input, String key) {
        Object value = input.get(key);
        if (!(value instanceof Number)) {
            throw new ApiException(400, "Field '" + key + "' must be a number.");
        }
        double number = ((Number) value).doubleValue();
        if (number < 1 || number != Math.rint(number) || number > Long.MAX_VALUE) {
            throw new ApiException(400, "Field '" + key + "' must be a positive whole number.");
        }
        return (long) number;
    }

    private static Long optionalLong(Map<String, Object> input, String key) {
        Object value = input.get(key);
        if (value == null || "".equals(value)) return null;
        return requiredLong(input, key);
    }

    private static String hashPassword(String password, String salt) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((salt + password).getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(hash);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 is unavailable.", e);
        }
    }

    private static boolean verifyPassword(String password, String stored) {
        if (stored == null) return false;
        int separator = stored.indexOf('$');
        if (separator <= 0 || separator == stored.length() - 1) return false;
        String salt = stored.substring(0, separator);
        byte[] expected;
        byte[] actual;
        try {
            expected = Base64.getDecoder().decode(stored.substring(separator + 1));
            actual = Base64.getDecoder().decode(hashPassword(password, salt));
        } catch (IllegalArgumentException e) {
            return false;
        }
        return MessageDigest.isEqual(expected, actual);
    }

    private static String randomToken(int bytes) {
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static boolean isDuplicateKey(SQLException e) {
        return "23000".equals(e.getSQLState()) || e.getErrorCode() == 1062;
    }

    private static String databaseErrorMessage(SQLException e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof ClassNotFoundException) {
                return "MySQL Connector/J is missing. Add lib/mysql-connector-j.jar to the runtime classpath.";
            }
            cause = cause.getCause();
        }
        String state = e.getSQLState();
        if (state != null && state.startsWith("08")) {
            return "Cannot connect to MySQL. Check that MySQL is running and CAREERPATH_DB_URL points to careerpath_db.";
        }
        if ("28000".equals(state)) {
            return "MySQL rejected the configured credentials. Check CAREERPATH_DB_USER and CAREERPATH_DB_PASSWORD.";
        }
        if (e.getErrorCode() == 1049) {
            return "MySQL is reachable, but careerpath_db does not exist. Import database\\careerpath.sql.";
        }
        return "Database operation failed. Confirm the careerpath_db schema is installed and MySQL credentials are correct.";
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) return Collections.emptyMap();
        Map<String, String> result = new HashMap<>();
        for (String part : rawQuery.split("&")) {
            int equals = part.indexOf('=');
            String key = equals < 0 ? part : part.substring(0, equals);
            String value = equals < 0 ? "" : part.substring(equals + 1);
            result.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return result;
    }

    private static String normalizeSkill(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9+#]+", " ").trim();
    }

    private static void addCommonHeaders(Headers headers) {
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("X-Frame-Options", "DENY");
        headers.set("Referrer-Policy", "strict-origin-when-cross-origin");
        headers.set("Cache-Control", "no-store");
    }

    private static void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = Json.stringify(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("error", message);
        return value;
    }

    private static List<Map<String, Object>> createCareers() {
        String[][] data = {
                {"Frontend Developer", "HTML, CSS, JavaScript, responsive design", "Build interfaces; learn JavaScript; create projects; learn a UI framework.", "Responsive Web Design; JavaScript certification"},
                {"Backend Developer", "Java, APIs, databases, data structures", "Learn Java; JDBC and SQL; REST APIs; testing and deployment.", "Java programming; database certification"},
                {"Full Stack Developer", "HTML, CSS, JavaScript, Java, SQL", "Learn frontend basics; build Java APIs; connect MySQL; deploy a full project.", "Full-stack web development"},
                {"Python Developer", "Python, SQL, APIs, testing", "Learn Python; practice data structures; build APIs; write tests.", "Python programming"},
                {"Java Developer", "Java, OOP, SQL, JDBC", "Learn Java fundamentals; OOP; JDBC; build and test applications.", "Oracle Java certification"},
                {"Data Analyst", "SQL, spreadsheets, statistics, visualization", "Learn SQL; study statistics; clean datasets; build dashboards.", "Microsoft Power BI Data Analyst"},
                {"Data Scientist", "Python, statistics, machine learning, SQL", "Learn Python; statistics; data preparation; machine learning projects.", "IBM Data Science; Google Advanced Data Analytics"},
                {"UI/UX Designer", "User research, wireframing, prototyping, accessibility", "Study design principles; conduct user research; prototype; test usability.", "Google UX Design"},
                {"Cybersecurity Analyst", "Networking, Linux, security fundamentals, scripting", "Learn networking; Linux; security concepts; practice in authorized labs.", "CompTIA Security+"},
                {"Cloud Engineer", "Linux, networking, cloud platforms, automation", "Learn Linux and networking; deploy cloud services; automate infrastructure.", "AWS Cloud Practitioner; Azure Fundamentals"},
                {"Software Tester", "Testing fundamentals, test design, SQL, automation", "Learn test cases; practice manual testing; SQL; add automation basics.", "ISTQB Foundation"}
        };
        List<Map<String, Object>> careers = new ArrayList<>();
        for (String[] row : data) {
            Map<String, Object> career = new LinkedHashMap<>();
            career.put("title", row[0]);
            career.put("description", "A career path focused on " + row[0].toLowerCase(Locale.ROOT) + " work and practical project experience.");
            career.put("required_skills", row[1]);
            career.put("roadmap", row[2]);
            career.put("certifications", row[3]);
            careers.add(career);
        }
        return Collections.unmodifiableList(careers);
    }

    private static final class Session {
        private final long userId;
        private final String role;
        private final long expiresAt;

        private Session(long userId, String role) {
            this.userId = userId;
            this.role = role;
            this.expiresAt = System.currentTimeMillis() + SESSION_LIFETIME_MILLIS;
        }
    }

    private static final class ApiException extends RuntimeException {
        private final int status;

        private ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private static final class Json {
        private static String stringify(Object value) {
            if (value == null) return "null";
            if (value instanceof String) return quote((String) value);
            if (value instanceof Number || value instanceof Boolean) return value.toString();
            if (value instanceof Map) {
                StringBuilder out = new StringBuilder("{");
                boolean first = true;
                for (Object entryObject : ((Map<?, ?>) value).entrySet()) {
                    Map.Entry<?, ?> entry = (Map.Entry<?, ?>) entryObject;
                    if (!first) out.append(',');
                    first = false;
                    out.append(quote(String.valueOf(entry.getKey())))
                            .append(':').append(stringify(entry.getValue()));
                }
                return out.append('}').toString();
            }
            if (value instanceof Iterable) {
                StringBuilder out = new StringBuilder("[");
                boolean first = true;
                for (Object item : (Iterable<?>) value) {
                    if (!first) out.append(',');
                    first = false;
                    out.append(stringify(item));
                }
                return out.append(']').toString();
            }
            return quote(value.toString());
        }

        private static String quote(String text) {
            StringBuilder out = new StringBuilder("\"");
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                switch (c) {
                    case '"': out.append("\\\""); break;
                    case '\\': out.append("\\\\"); break;
                    case '\b': out.append("\\b"); break;
                    case '\f': out.append("\\f"); break;
                    case '\n': out.append("\\n"); break;
                    case '\r': out.append("\\r"); break;
                    case '\t': out.append("\\t"); break;
                    default:
                        if (c < 0x20) {
                            out.append(String.format("\\u%04x", (int) c));
                        } else {
                            out.append(c);
                        }
                }
            }
            return out.append('"').toString();
        }
    }

    private static final class JsonParser {
        private final String input;
        private int index;

        private JsonParser(String input) {
            this.input = input;
        }

        private Object parse() {
            skipWhitespace();
            Object value = parseValue();
            skipWhitespace();
            if (index != input.length()) fail();
            return value;
        }

        private Object parseValue() {
            skipWhitespace();
            if (index >= input.length()) return fail();
            char current = input.charAt(index);
            if (current == '{') return parseObject();
            if (current == '[') return parseArray();
            if (current == '"') return parseString();
            if (current == 't' && consumeLiteral("true")) return Boolean.TRUE;
            if (current == 'f' && consumeLiteral("false")) return Boolean.FALSE;
            if (current == 'n' && consumeLiteral("null")) return null;
            if (current == '-' || Character.isDigit(current)) return parseNumber();
            return fail();
        }

        private Map<String, Object> parseObject() {
            Map<String, Object> result = new LinkedHashMap<>();
            expect('{');
            skipWhitespace();
            if (consume('}')) return result;
            while (true) {
                skipWhitespace();
                if (index >= input.length() || input.charAt(index) != '"') return fail();
                String key = parseString();
                skipWhitespace();
                expect(':');
                if (result.containsKey(key)) return fail();
                result.put(key, parseValue());
                skipWhitespace();
                if (consume('}')) return result;
                expect(',');
            }
        }

        private List<Object> parseArray() {
            List<Object> result = new ArrayList<>();
            expect('[');
            skipWhitespace();
            if (consume(']')) return result;
            while (true) {
                result.add(parseValue());
                skipWhitespace();
                if (consume(']')) return result;
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder result = new StringBuilder();
            while (index < input.length()) {
                char c = input.charAt(index++);
                if (c == '"') return result.toString();
                if (c == '\\') {
                    if (index >= input.length()) return fail();
                    char escaped = input.charAt(index++);
                    switch (escaped) {
                        case '"': result.append('"'); break;
                        case '\\': result.append('\\'); break;
                        case '/': result.append('/'); break;
                        case 'b': result.append('\b'); break;
                        case 'f': result.append('\f'); break;
                        case 'n': result.append('\n'); break;
                        case 'r': result.append('\r'); break;
                        case 't': result.append('\t'); break;
                        case 'u':
                            if (index + 4 > input.length()) return fail();
                            try {
                                result.append((char) Integer.parseInt(input.substring(index, index + 4), 16));
                            } catch (NumberFormatException e) {
                                return fail();
                            }
                            index += 4;
                            break;
                        default: return fail();
                    }
                } else {
                    if (c < 0x20) return fail();
                    result.append(c);
                }
            }
            return fail();
        }

        private Number parseNumber() {
            int start = index;
            if (consume('-') && index >= input.length()) return fail();
            if (consume('0')) {
                if (index < input.length() && Character.isDigit(input.charAt(index))) return fail();
            } else {
                if (index >= input.length() || !Character.isDigit(input.charAt(index))) return fail();
                while (index < input.length() && Character.isDigit(input.charAt(index))) index++;
            }
            boolean decimal = false;
            if (consume('.')) {
                decimal = true;
                if (index >= input.length() || !Character.isDigit(input.charAt(index))) return fail();
                while (index < input.length() && Character.isDigit(input.charAt(index))) index++;
            }
            if (index < input.length() && (input.charAt(index) == 'e' || input.charAt(index) == 'E')) {
                decimal = true;
                index++;
                if (index < input.length() && (input.charAt(index) == '+' || input.charAt(index) == '-')) index++;
                if (index >= input.length() || !Character.isDigit(input.charAt(index))) return fail();
                while (index < input.length() && Character.isDigit(input.charAt(index))) index++;
            }
            String number = input.substring(start, index);
            try {
                if (decimal) return Double.valueOf(number);
                return Long.valueOf(number);
            } catch (NumberFormatException e) {
                return fail();
            }
        }

        private boolean consumeLiteral(String literal) {
            if (!input.startsWith(literal, index)) return false;
            index += literal.length();
            return true;
        }

        private boolean consume(char expected) {
            if (index < input.length() && input.charAt(index) == expected) {
                index++;
                return true;
            }
            return false;
        }

        private void expect(char expected) {
            if (!consume(expected)) fail();
        }

        private void skipWhitespace() {
            while (index < input.length() && Character.isWhitespace(input.charAt(index))) index++;
        }

        private <T> T fail() {
            throw new IllegalArgumentException("Invalid JSON at " + index);
        }
    }
}
