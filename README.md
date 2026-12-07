# CareerPath

CareerPath is a Java 17 `HttpServer` and JDBC application. It serves the responsive frontend from `public/` and stores application data in MySQL `careerpath_db`.

## Setup

1. Install Java 17 or newer and MySQL/MariaDB.
2. Run `database/careerpath.sql` in MySQL Workbench, or from Command Prompt:

   ```bat
   mysql -u root -p < database\careerpath.sql
   ```

   The script creates the database and feature tables and seeds sample jobs and quizzes. Student accounts can sign in immediately after registration.
3. Configure the database before starting Java. `DB.java` defaults to `localhost:3306/careerpath_db`, user `root`, and an empty password. Set these environment variables when your MySQL account differs:

   ```powershell
   $env:CAREERPATH_DB_URL = "jdbc:mysql://localhost:3306/careerpath_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
   $env:CAREERPATH_DB_USER = "root"
   $env:CAREERPATH_DB_PASSWORD = "your-local-password"
   ```

4. Compile and start from the project root:

   ```powershell
   javac --release 17 -cp "lib\*" -d out src\DB.java src\Main.java
   java -cp "out;lib\*" Main
   ```

5. Open `http://127.0.0.1:8080/`.

PDF resume reading and generation use Apache PDFBox. The required JDBC and PDFBox libraries are in `lib/`; VS Code is configured to include them.

## Admin account

Admin registration is not public. Stop the server, then run this command in an interactive terminal and follow the prompts:

```powershell
java -cp "out;lib\*" Main --create-admin
```

It reads the password without echoing it and stores a salted SHA-256 hash. Sign in through the usual login page; admins are routed to `admin.html`. Students can sign in as soon as they register.

## Features

- Student registration and login, job search, and career guidance
- Resume builder with PDF download and PDF quality analysis
- Timed aptitude and coding mock tests with saved scores and answer review
- Guided mock-interview questions with structured practice feedback
- Student/alumni interview experiences with likes
- Project file uploads with improvement prompts
- Stage-based career roadmaps, career skill-gap analysis, and leaderboard
- Admin overview of student details, test marks, resume scores, jobs, and applications

The resume percentage is an application-defined quality estimate, not an official ATS score or hiring guarantee. Mock-interview feedback uses local answer-structure heuristics; no external AI service is configured.

Uploaded resumes and project files are stored under `uploads/`, outside the public web root. Keep that folder private and backed up according to your deployment's data-retention policy.
