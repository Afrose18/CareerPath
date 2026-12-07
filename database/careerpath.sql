CREATE DATABASE IF NOT EXISTS careerpath_db
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE careerpath_db;

CREATE TABLE IF NOT EXISTS users (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  full_name VARCHAR(120) NOT NULL,
  email VARCHAR(254) NOT NULL,
  username VARCHAR(50) NOT NULL,
  password_hash VARCHAR(128) NOT NULL,
  `role` ENUM('student', 'expert', 'admin') NOT NULL DEFAULT 'student',
  education VARCHAR(160) NOT NULL DEFAULT '',
  college VARCHAR(180) NOT NULL DEFAULT '',
  graduation_year SMALLINT UNSIGNED NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uq_users_email (email),
  UNIQUE KEY uq_users_username (username),
  KEY idx_users_role (`role`)
) ENGINE=InnoDB;

SET @careerpath_drop_approval_sql = IF(
  EXISTS(
    SELECT 1
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'users'
      AND column_name = 'approval_status'
  ),
  'ALTER TABLE users DROP COLUMN approval_status',
  'SELECT 1'
);
PREPARE careerpath_drop_approval_stmt FROM @careerpath_drop_approval_sql;
EXECUTE careerpath_drop_approval_stmt;
DEALLOCATE PREPARE careerpath_drop_approval_stmt;

CREATE TABLE IF NOT EXISTS jobs (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  title VARCHAR(160) NOT NULL,
  company VARCHAR(160) NOT NULL,
  location VARCHAR(160) NOT NULL,
  description TEXT NOT NULL,
  required_skills TEXT NOT NULL,
  employment_type VARCHAR(40) NOT NULL DEFAULT 'Full-time',
  is_sample BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_jobs_title (title),
  KEY idx_jobs_location (location)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS resumes (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id BIGINT UNSIGNED NOT NULL,
  original_filename VARCHAR(255) NOT NULL,
  file_path VARCHAR(500) NOT NULL,
  score TINYINT UNSIGNED NULL,
  analysis_json JSON NULL,
  uploaded_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_resumes_user_uploaded (user_id, uploaded_at),
  CONSTRAINT fk_resumes_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
  CONSTRAINT chk_resumes_score CHECK (score IS NULL OR score <= 100)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS job_applications (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id BIGINT UNSIGNED NOT NULL,
  job_id BIGINT UNSIGNED NOT NULL,
  resume_id BIGINT UNSIGNED NULL,
  cover_letter TEXT NULL,
  status ENUM('Applied', 'Under Review', 'Shortlisted', 'Interview', 'Rejected', 'Selected')
    NOT NULL DEFAULT 'Applied',
  applied_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uq_applications_user_job (user_id, job_id),
  KEY idx_applications_job_status (job_id, status),
  CONSTRAINT fk_applications_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
  CONSTRAINT fk_applications_job FOREIGN KEY (job_id) REFERENCES jobs (id) ON DELETE CASCADE,
  CONSTRAINT fk_applications_resume FOREIGN KEY (resume_id) REFERENCES resumes (id) ON DELETE SET NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS mock_tests (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  title VARCHAR(160) NOT NULL,
  category VARCHAR(80) NOT NULL,
  duration_minutes SMALLINT UNSIGNED NOT NULL DEFAULT 30,
  is_active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_mock_tests_active_category (is_active, category)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS questions (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  mock_test_id BIGINT UNSIGNED NOT NULL,
  question_text TEXT NOT NULL,
  option_a VARCHAR(500) NOT NULL,
  option_b VARCHAR(500) NOT NULL,
  option_c VARCHAR(500) NOT NULL,
  option_d VARCHAR(500) NOT NULL,
  correct_option ENUM('A', 'B', 'C', 'D') NOT NULL,
  explanation TEXT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_questions_test (mock_test_id),
  CONSTRAINT fk_questions_test FOREIGN KEY (mock_test_id) REFERENCES mock_tests (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS expert_posts (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  expert_id BIGINT UNSIGNED NOT NULL,
  title VARCHAR(200) NOT NULL,
  category VARCHAR(80) NOT NULL,
  content TEXT NOT NULL,
  is_approved BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_expert_posts_approved_date (is_approved, created_at),
  CONSTRAINT fk_expert_posts_user FOREIGN KEY (expert_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS resume_builds (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id BIGINT UNSIGNED NOT NULL,
  full_name VARCHAR(120) NOT NULL,
  skills TEXT NOT NULL,
  education TEXT NOT NULL,
  projects TEXT NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_resume_builds_user (user_id, updated_at),
  CONSTRAINT fk_resume_builds_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS mock_test_results (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id BIGINT UNSIGNED NOT NULL,
  mock_test_id BIGINT UNSIGNED NOT NULL,
  marks SMALLINT UNSIGNED NOT NULL,
  total_questions SMALLINT UNSIGNED NOT NULL,
  correct_answers SMALLINT UNSIGNED NOT NULL,
  answers_json JSON NOT NULL,
  completed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_test_results_user_score (user_id, marks, completed_at),
  KEY idx_test_results_test (mock_test_id),
  CONSTRAINT fk_test_results_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
  CONSTRAINT fk_test_results_test FOREIGN KEY (mock_test_id) REFERENCES mock_tests (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS mock_interview_results (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id BIGINT UNSIGNED NOT NULL,
  answers_json JSON NOT NULL,
  feedback_json JSON NOT NULL,
  completed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_interview_results_user (user_id, completed_at),
  CONSTRAINT fk_interview_results_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS experience_posts (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id BIGINT UNSIGNED NOT NULL,
  title VARCHAR(200) NOT NULL,
  interview_role VARCHAR(160) NOT NULL,
  company VARCHAR(160) NOT NULL DEFAULT '',
  content TEXT NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_experience_posts_created (created_at),
  CONSTRAINT fk_experience_posts_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS experience_likes (
  post_id BIGINT UNSIGNED NOT NULL,
  user_id BIGINT UNSIGNED NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (post_id, user_id),
  CONSTRAINT fk_experience_likes_post FOREIGN KEY (post_id) REFERENCES experience_posts (id) ON DELETE CASCADE,
  CONSTRAINT fk_experience_likes_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS project_uploads (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  user_id BIGINT UNSIGNED NOT NULL,
  title VARCHAR(180) NOT NULL,
  description TEXT NOT NULL,
  original_filename VARCHAR(255) NOT NULL,
  file_path VARCHAR(500) NOT NULL,
  improvement_ideas JSON NOT NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  KEY idx_project_uploads_user (user_id, created_at),
  CONSTRAINT fk_project_uploads_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB;

INSERT INTO jobs (title, company, location, description, required_skills, employment_type, is_sample)
SELECT 'Junior Frontend Developer', 'CareerPath Demo Company', 'Remote',
       'Sample vacancy for demonstrating job search and application features.',
       'HTML, CSS, JavaScript, Bootstrap', 'Full-time', TRUE
WHERE NOT EXISTS (
  SELECT 1 FROM jobs WHERE title = 'Junior Frontend Developer'
    AND company = 'CareerPath Demo Company'
);

INSERT INTO jobs (title, company, location, description, required_skills, employment_type, is_sample)
SELECT 'Java Developer Intern', 'CareerPath Demo Company', 'Bengaluru',
       'Sample internship listing for demonstrating job search and application features.',
       'Java, SQL, JDBC, Git', 'Internship', TRUE
WHERE NOT EXISTS (
  SELECT 1 FROM jobs WHERE title = 'Java Developer Intern'
    AND company = 'CareerPath Demo Company'
);

INSERT INTO mock_tests (title, category, duration_minutes, is_active)
SELECT 'Java Fundamentals Sample Test', 'Java', 20, TRUE
WHERE NOT EXISTS (
  SELECT 1 FROM mock_tests WHERE title = 'Java Fundamentals Sample Test'
);

INSERT INTO mock_tests (title, category, duration_minutes, is_active)
SELECT 'Aptitude Practice', 'Aptitude', 10, TRUE
WHERE NOT EXISTS (SELECT 1 FROM mock_tests WHERE title = 'Aptitude Practice');

INSERT INTO mock_tests (title, category, duration_minutes, is_active)
SELECT 'Coding Fundamentals', 'Coding', 10, TRUE
WHERE NOT EXISTS (SELECT 1 FROM mock_tests WHERE title = 'Coding Fundamentals');

INSERT INTO questions (mock_test_id, question_text, option_a, option_b, option_c, option_d, correct_option, explanation)
SELECT t.id, 'A train travels 120 km in 2 hours. What is its average speed?', '40 km/h', '50 km/h', '60 km/h', '80 km/h', 'C', 'Average speed is distance divided by time: 120 / 2 = 60 km/h.'
FROM mock_tests t WHERE t.title = 'Aptitude Practice'
  AND NOT EXISTS (SELECT 1 FROM questions q WHERE q.mock_test_id = t.id);

INSERT INTO questions (mock_test_id, question_text, option_a, option_b, option_c, option_d, correct_option, explanation)
SELECT t.id, 'What is 15% of 200?', '20', '25', '30', '35', 'C', '15% of 200 is 0.15 × 200 = 30.'
FROM mock_tests t WHERE t.title = 'Aptitude Practice'
  AND (SELECT COUNT(*) FROM questions q WHERE q.mock_test_id = t.id) < 2;

INSERT INTO questions (mock_test_id, question_text, option_a, option_b, option_c, option_d, correct_option, explanation)
SELECT t.id, 'Which data structure uses Last In, First Out (LIFO)?', 'Queue', 'Stack', 'Linked list', 'Tree', 'B', 'A stack removes the most recently added item first.'
FROM mock_tests t WHERE t.title = 'Coding Fundamentals'
  AND NOT EXISTS (SELECT 1 FROM questions q WHERE q.mock_test_id = t.id);

INSERT INTO questions (mock_test_id, question_text, option_a, option_b, option_c, option_d, correct_option, explanation)
SELECT t.id, 'What is the time complexity of binary search on a sorted array?', 'O(1)', 'O(log n)', 'O(n)', 'O(n²)', 'B', 'Binary search halves the remaining search space at each step.'
FROM mock_tests t WHERE t.title = 'Coding Fundamentals'
  AND (SELECT COUNT(*) FROM questions q WHERE q.mock_test_id = t.id) < 2;

INSERT INTO questions (mock_test_id, question_text, option_a, option_b, option_c, option_d, correct_option, explanation)
SELECT t.id, 'Which Java concept allows one class to inherit fields and methods from another?', 'Encapsulation', 'Inheritance', 'Compilation', 'Serialization', 'B', 'Inheritance lets a class reuse and extend behavior from a parent class.'
FROM mock_tests t WHERE t.title = 'Java Fundamentals Sample Test'
  AND NOT EXISTS (SELECT 1 FROM questions q WHERE q.mock_test_id = t.id);

INSERT INTO questions (mock_test_id, question_text, option_a, option_b, option_c, option_d, correct_option, explanation)
SELECT t.id, 'Which keyword declares a class-level method that can be called without an instance?', 'final', 'private', 'static', 'void', 'C', 'A static method belongs to the class rather than a particular object.'
FROM mock_tests t WHERE t.title = 'Java Fundamentals Sample Test'
  AND (SELECT COUNT(*) FROM questions q WHERE q.mock_test_id = t.id) < 2;

-- Public registration cannot create admin users. Create and provision admin accounts
-- through a trusted administrative process; never store a plaintext password here.
