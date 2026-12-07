(() => {
  const token = sessionStorage.getItem("careerpath_token");
  let user;
  try {
    user = JSON.parse(sessionStorage.getItem("careerpath_user") || "null");
  } catch (_) {
    user = null;
  }
  const tool = document.body.dataset.tool;
  if (!token || !user) {
    window.location.replace("index.html#login");
    return;
  }
  if (tool === "admin" && user.role !== "admin") {
    window.location.replace("dashboard.html");
    return;
  }
  if (tool !== "admin" && user.role !== "student") {
    window.location.replace(user.role === "admin" ? "admin.html" : "index.html#login");
    return;
  }

  const nav = document.getElementById("portalNav");
  const links = tool === "admin" ? [["Admin dashboard", "admin.html"]] : [
    ["Home", "dashboard.html"],
    ["Resume builder", "resume-builder.html"],
    ["Resume score", "resume-score.html"],
    ["Mock interview", "mock-interview.html"],
    ["Mock tests", "mock-tests.html"],
    ["Experiences", "experience.html"],
    ["Projects", "projects.html"],
    ["Roadmap", "roadmap.html"],
    ["Skill gap", "skill-gap.html"],
    ["Leaderboard", "leaderboard.html"]
  ];
  links.forEach(([label, href]) => {
    const link = document.createElement("a");
    link.href = href;
    link.textContent = label;
    if (href === `${tool}.html` || (tool === "experiences" && href === "experience.html")) {
      link.className = "is-current";
      link.setAttribute("aria-current", "page");
    }
    nav.append(link);
  });
  const logout = document.createElement("button");
  logout.type = "button";
  logout.className = "btn btn-outline-secondary btn-sm";
  logout.textContent = "Log out";
  logout.addEventListener("click", async () => {
    try {
      await api("/api/auth/logout", { method: "POST" });
    } finally {
      sessionStorage.removeItem("careerpath_token");
      sessionStorage.removeItem("careerpath_user");
      window.location.href = "index.html";
    }
  });
  nav.append(logout);

  async function api(path, options = {}) {
    const response = await fetch(path, {
      ...options,
      headers: {
        Authorization: `Bearer ${token}`,
        ...(options.body ? { "Content-Type": "application/json" } : {}),
        ...(options.headers || {})
      }
    });
    const type = response.headers.get("content-type") || "";
    const result = type.includes("application/json") ? await response.json() : await response.blob();
    if (!response.ok) throw new Error(result.error || "Could not complete the request.");
    return result;
  }

  function node(tag, className, text) {
    const element = document.createElement(tag);
    if (className) element.className = className;
    if (text !== undefined) element.textContent = text;
    return element;
  }

  function setMessage(id, text, isError = false) {
    const target = document.getElementById(id);
    if (!target) return;
    target.textContent = text;
    target.className = `form-message${text ? (isError ? " is-error" : " is-success") : ""}`;
  }

  function submitButton(form, busyText, done) {
    const button = form.querySelector('button[type="submit"]');
    button.disabled = true;
    button.dataset.originalText = button.textContent;
    button.textContent = busyText;
    return () => {
      button.disabled = false;
      button.textContent = done || button.dataset.originalText;
    };
  }

  function fileToBase64(file) {
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onerror = () => reject(new Error("Could not read the selected file."));
      reader.onload = () => resolve(String(reader.result).split(",", 2)[1] || "");
      reader.readAsDataURL(file);
    });
  }

  function displayScore(container, result, scoreName = "Resume quality score") {
    container.replaceChildren();
    const card = node("article", "result-card");
    const head = node("div", "score-header");
    const score = node("strong", "score-number", `${result.score}%`);
    const label = node("div", "");
    label.append(node("span", "eyebrow", scoreName), node("p", "score-caption", "A quality estimate to guide your next edits"));
    head.append(score, label);
    card.append(head);
    if (Array.isArray(result.breakdown)) {
      result.breakdown.forEach((item) => {
        const row = node("div", "score-row");
        const top = node("div", "score-row-top");
        top.append(node("span", "", item.category), node("strong", "", `${item.percentage}% · ${item.weight}% weight`));
        const track = node("div", "score-track");
        const fill = node("span", "score-fill");
        fill.style.width = `${item.percentage}%`;
        track.append(fill);
        row.append(top, track);
        card.append(row);
      });
    }
    if (Array.isArray(result.strengths) && result.strengths.length) {
      card.append(node("h3", "result-subheading", "What’s working"));
      card.append(node("p", "result-copy", result.strengths.join(" · ")));
    }
    if (Array.isArray(result.improvement_tips) && result.improvement_tips.length) {
      card.append(node("h3", "result-subheading", "Ideas to improve"));
      const list = node("ul", "result-list");
      result.improvement_tips.forEach((tip) => list.append(node("li", "", tip)));
      card.append(list);
    }
    if (result.target) card.append(node("p", "result-note", result.target));
    if (result.notice) card.append(node("p", "result-note", result.notice));
    container.append(card);
  }

  async function initResumeBuilder() {
    const form = document.getElementById("resumeBuildForm");
    form.elements.full_name.value = user.full_name || "";
    form.addEventListener("submit", async (event) => {
      event.preventDefault();
      setMessage("resumeBuildMessage", "");
      const reset = submitButton(form, "Creating your PDF…");
      try {
        const blob = await api("/api/resumes/build", {
          method: "POST",
          body: JSON.stringify({
            full_name: form.elements.full_name.value.trim(),
            skills: form.elements.skills.value.trim(),
            education: form.elements.education.value.trim(),
            projects: form.elements.projects.value.trim()
          })
        });
        const url = URL.createObjectURL(blob);
        const link = node("a");
        link.href = url;
        link.download = "CareerPath-Resume.pdf";
        link.click();
        URL.revokeObjectURL(url);
        setMessage("resumeBuildMessage", "Resume saved and downloaded as a PDF.");
      } catch (error) {
        setMessage("resumeBuildMessage", error.message, true);
      } finally {
        reset();
      }
    });
  }

  async function initResumeScore() {
    document.getElementById("resumeUploadForm").addEventListener("submit", async (event) => {
      event.preventDefault();
      const form = event.currentTarget;
      const file = form.elements.resumeFile.files[0];
      if (!file) return;
      if (file.size > 4 * 1024 * 1024) {
        setMessage("resumeScoreMessage", "Choose a PDF smaller than 4 MB.", true);
        return;
      }
      const reset = submitButton(form, "Analyzing PDF…");
      setMessage("resumeScoreMessage", "");
      document.getElementById("resumeScoreResults").replaceChildren();
      try {
        const result = await api("/api/resumes/upload", {
          method: "POST",
          body: JSON.stringify({ filename: file.name, data_base64: await fileToBase64(file) })
        });
        displayScore(document.getElementById("resumeScoreResults"), result, "ATS-style resume score");
        setMessage("resumeScoreMessage", `Analysis complete. Your score is ${result.score}%.`);
      } catch (error) {
        setMessage("resumeScoreMessage", error.message, true);
      } finally {
        reset();
      }
    });
  }

  async function initMockInterview() {
    const form = document.getElementById("interviewForm");
    const questionsBox = document.getElementById("interviewQuestions");
    try {
      const questions = await api("/api/mock-interviews/questions");
      questionsBox.replaceChildren();
      questions.forEach((item) => {
        const wrapper = node("div", "question-block");
        const label = node("label", "form-label", item.question);
        label.htmlFor = `answer-${item.id}`;
        const textarea = node("textarea", "form-control");
        textarea.id = `answer-${item.id}`;
        textarea.name = String(item.id);
        textarea.rows = 3;
        textarea.maxLength = 4000;
        textarea.placeholder = "Use a specific example. Describe your actions and what you learned.";
        wrapper.append(label, textarea);
        questionsBox.append(wrapper);
      });
    } catch (error) {
      questionsBox.replaceChildren(node("p", "error-state", error.message));
      form.querySelector('button[type="submit"]').disabled = true;
      return;
    }
    form.addEventListener("submit", async (event) => {
      event.preventDefault();
      const answers = {};
      new FormData(form).forEach((value, key) => { answers[key] = value; });
      const reset = submitButton(form, "Reviewing answers…");
      try {
        const result = await api("/api/mock-interviews/submit", {
          method: "POST", body: JSON.stringify({ answers })
        });
        const output = document.getElementById("interviewResults");
        output.replaceChildren();
        const card = node("article", "result-card");
        card.append(node("span", "eyebrow", "Practice review"));
        card.append(node("h2", "feedback-score", `Overall structure score: ${result.score}%`));
        card.append(node("p", "result-copy", `${result.answered} of ${result.total_questions} questions answered.`));
        result.feedback.forEach((item) => {
          const entry = node("div", "feedback-item");
          entry.append(node("h3", "result-subheading", item.question));
          entry.append(node("p", "result-copy", `${item.score}% — ${item.feedback}`));
          card.append(entry);
        });
        card.append(node("p", "result-note", result.notice));
        output.append(card);
      } catch (error) {
        setMessage("interviewMessage", error.message, true);
      } finally {
        reset();
      }
    });
  }

  async function initMockTests() {
    const select = document.getElementById("testSelect");
    const area = document.getElementById("testQuestions");
    const start = document.getElementById("testStart");
    const submit = document.getElementById("testSubmit");
    let activeTest = null;
    let timerId = null;
    let remaining = 0;
    let submitted = false;
    const stopTimer = () => {
      if (timerId) window.clearInterval(timerId);
      timerId = null;
    };
    const finish = async () => {
      if (!activeTest || submitted) return;
      submitted = true;
      stopTimer();
      submit.disabled = true;
      const answers = {};
      area.querySelectorAll('input[type="radio"]:checked').forEach((input) => { answers[input.name] = input.value; });
      try {
        const result = await api(`/api/mock-tests/${activeTest.id}/submit`, {
          method: "POST", body: JSON.stringify({ answers })
        });
        area.replaceChildren();
        submit.hidden = true;
        start.hidden = false;
        const output = document.getElementById("testResults");
        output.replaceChildren();
        const card = node("article", "result-card");
        card.append(node("span", "eyebrow", "Test results"));
        card.append(node("h2", "feedback-score", `${result.marks}% · ${result.correct_answers} correct answers`));
        card.append(node("p", "result-copy", `${result.correct_answers} correct out of ${result.total_questions} questions.`));
        result.review.forEach((item, index) => {
          const row = node("div", "feedback-item");
          row.append(node("h3", "result-subheading", `Question ${index + 1}: ${item.correct ? "Correct" : "Review this answer"}`));
          row.append(node("p", "result-copy", `Correct answer: ${item.correct_answer}. ${item.explanation || ""}`));
          card.append(row);
        });
        output.append(card);
      } catch (error) {
        submitted = false;
        setMessage("testMessage", error.message, true);
        submit.disabled = false;
      }
    };
    try {
      const tests = await api("/api/mock-tests");
      select.replaceChildren(node("option", "", "Choose a quiz"));
      tests.forEach((test) => {
        const option = node("option", "", `${test.category} · ${test.title} (${test.question_count} questions)`);
        option.value = test.id;
        option.dataset.minutes = test.duration_minutes;
        select.append(option);
      });
      if (!tests.length) setMessage("testMessage", "No quizzes are available yet.", true);
    } catch (error) {
      setMessage("testMessage", error.message, true);
      return;
    }
    select.addEventListener("change", () => {
      const option = select.selectedOptions[0];
      document.getElementById("testDuration").textContent = option && option.value
        ? `${option.dataset.minutes} minutes`
        : "Pick a test to begin.";
      document.getElementById("testResults").replaceChildren();
    });
    start.addEventListener("click", async () => {
      if (!select.value) {
        setMessage("testMessage", "Choose a quiz first.", true);
        return;
      }
      setMessage("testMessage", "");
      start.disabled = true;
      try {
        const questions = await api(`/api/mock-tests/${select.value}/questions`);
        activeTest = { id: select.value };
        submitted = false;
        area.replaceChildren();
        questions.forEach((question, index) => {
          const block = node("fieldset", "question-block");
          block.append(node("legend", "form-label", `${index + 1}. ${question.question}`));
          question.options.forEach((option, choice) => {
            const label = node("label", "quiz-option");
            const radio = node("input");
            radio.type = "radio";
            radio.name = String(question.id);
            radio.value = "ABCD"[choice];
            label.append(radio, node("span", "", `${"ABCD"[choice]}. ${option}`));
            block.append(label);
          });
          area.append(block);
        });
        document.getElementById("testResults").replaceChildren();
        start.hidden = true;
        submit.hidden = false;
        submit.disabled = false;
        remaining = Number(select.selectedOptions[0].dataset.minutes) * 60;
        const timer = document.getElementById("testTimer");
        const tick = () => {
          timer.textContent = `${Math.floor(remaining / 60)}:${String(remaining % 60).padStart(2, "0")} remaining`;
          if (remaining <= 0) finish();
          remaining--;
        };
        tick();
        timerId = window.setInterval(tick, 1000);
      } catch (error) {
        setMessage("testMessage", error.message, true);
      } finally {
        start.disabled = false;
      }
    });
    submit.addEventListener("click", finish);
  }

  async function loadExperiences() {
    const feed = document.getElementById("experienceFeed");
    try {
      const posts = await api("/api/experiences");
      feed.replaceChildren();
      if (!posts.length) {
        feed.append(node("p", "empty-state", "No experiences yet. Share what you learned."));
        return;
      }
      posts.forEach((post) => {
        const card = node("article", "experience-card");
        const meta = node("div", "experience-meta");
        meta.append(node("span", "experience-author", post.author));
        meta.append(node("span", "sample-tag", post.author_type));
        meta.append(node("span", "experience-company", post.company || post.interview_role));
        card.append(meta, node("h3", "", post.title), node("p", "experience-copy", post.content));
        const like = node("button", "like-button", `♡ ${post.like_count} · Like`);
        like.type = "button";
        like.disabled = post.liked_by_me;
        if (post.liked_by_me) like.textContent = `♥ ${post.like_count} · Liked`;
        like.addEventListener("click", async () => {
          like.disabled = true;
          try {
            const result = await api(`/api/experiences/${post.id}/like`, { method: "POST" });
            like.textContent = `♥ ${result.like_count} · Liked`;
          } catch (error) {
            setMessage("experienceMessage", error.message, true);
            like.disabled = false;
          }
        });
        card.append(like);
        feed.append(card);
      });
    } catch (error) {
      feed.replaceChildren(node("p", "error-state", error.message));
    }
  }

  async function initExperiences() {
    const form = document.getElementById("experienceForm");
    form.addEventListener("submit", async (event) => {
      event.preventDefault();
      const reset = submitButton(form, "Publishing…");
      try {
        await api("/api/experiences", {
          method: "POST",
          body: JSON.stringify({
            title: form.elements.experienceTitle.value.trim(),
            interview_role: form.elements.interviewRole.value.trim(),
            company: form.elements.experienceCompany.value.trim(),
            content: form.elements.experienceContent.value.trim()
          })
        });
        form.reset();
        setMessage("experienceMessage", "Your experience is now shared with the community.");
        await loadExperiences();
      } catch (error) {
        setMessage("experienceMessage", error.message, true);
      } finally {
        reset();
      }
    });
    await loadExperiences();
  }

  async function initProjects() {
    const feed = document.getElementById("projectFeed");
    const refresh = async () => {
      try {
        const projects = await api("/api/projects");
        feed.replaceChildren();
        if (!projects.length) {
          feed.append(node("p", "empty-state", "Your uploaded projects will appear here."));
          return;
        }
        projects.forEach((project) => {
          const card = node("article", "experience-card");
          card.append(node("span", "eyebrow", project.filename), node("h3", "", project.title));
          card.append(node("p", "experience-copy", project.description));
          const list = node("ul", "result-list");
          (project.improvement_ideas || []).forEach((idea) => list.append(node("li", "", idea)));
          card.append(node("h4", "result-subheading", "Ideas to improve"), list);
          feed.append(card);
        });
      } catch (error) {
        feed.replaceChildren(node("p", "error-state", error.message));
      }
    };
    const form = document.getElementById("projectForm");
    form.addEventListener("submit", async (event) => {
      event.preventDefault();
      const file = form.elements.projectFile.files[0];
      if (!file || file.size > 4 * 1024 * 1024) {
        setMessage("projectMessage", "Choose a project file smaller than 4 MB.", true);
        return;
      }
      const reset = submitButton(form, "Uploading project…");
      try {
        const result = await api("/api/projects", {
          method: "POST",
          body: JSON.stringify({
            title: form.elements.projectTitle.value.trim(),
            description: form.elements.projectDescription.value.trim(),
            filename: file.name,
            data_base64: await fileToBase64(file)
          })
        });
        form.reset();
        setMessage("projectMessage", result.message);
        const ideas = node("ul", "result-list");
        result.improvement_ideas.forEach((idea) => ideas.append(node("li", "", idea)));
        document.getElementById("projectMessage").append(ideas);
        await refresh();
      } catch (error) {
        setMessage("projectMessage", error.message, true);
      } finally {
        reset();
      }
    });
    await refresh();
  }

  async function initRoadmap() {
    const select = document.getElementById("roadmapStage");
    const output = document.getElementById("roadmapSteps");
    const render = async () => {
      output.replaceChildren(node("p", "loading-state", "Building your roadmap…"));
      try {
        const result = await api(`/api/roadmaps?stage=${encodeURIComponent(select.value)}`);
        const list = node("ol", "roadmap-list");
        result.steps.forEach((step) => list.append(node("li", "", step)));
        output.replaceChildren(list);
      } catch (error) {
        output.replaceChildren(node("p", "error-state", error.message));
      }
    };
    select.addEventListener("change", render);
    await render();
  }

  async function initSkillGap() {
    const goal = document.getElementById("careerGoal");
    try {
      const careers = await api("/api/careers");
      goal.replaceChildren();
      careers.forEach((career) => {
        const option = node("option", "", career.title);
        option.value = career.title;
        goal.append(option);
      });
    } catch (error) {
      setMessage("skillGapMessage", error.message, true);
    }
    document.getElementById("skillGapForm").addEventListener("submit", async (event) => {
      event.preventDefault();
      setMessage("skillGapMessage", "");
      try {
        const result = await api("/api/skill-gap", {
          method: "POST",
          body: JSON.stringify({
            career_goal: goal.value,
            skills: document.getElementById("currentSkills").value
          })
        });
        const output = document.getElementById("skillGapResults");
        output.replaceChildren();
        const card = node("article", "result-card");
        card.append(node("span", "eyebrow", result.career_goal), node("h2", "result-subheading", "Your skill comparison"));
        const have = node("div", "skill-column");
        have.append(node("h3", "skill-present-title", `Skills you have (${result.skills_you_have.length})`));
        have.append(node("p", "result-copy", result.skills_you_have.join(" · ") || "Add any skills you currently practice."));
        const missing = node("div", "skill-column");
        missing.append(node("h3", "skill-missing-title", `Skills to build (${result.missing_skills.length})`));
        missing.append(node("p", "result-copy", result.missing_skills.join(" · ") || "You listed all the baseline skills."));
        card.append(have, missing, node("p", "result-note", result.suggestion));
        output.append(card);
      } catch (error) {
        setMessage("skillGapMessage", error.message, true);
      }
    });
  }

  async function initLeaderboard() {
    const body = document.getElementById("leaderboardRows");
    try {
      const students = await api("/api/leaderboard");
      body.replaceChildren();
      if (!students.length) {
        const row = node("tr");
        const cell = node("td", "", "No approved student scores yet.");
        cell.colSpan = 6;
        row.append(cell);
        body.append(row);
        return;
      }
      students.forEach((student) => {
        const row = node("tr");
        [student.rank, student.student, student.college || "—", `${student.test_marks}%`, `${student.resume_score}%`, `${student.overall_score}%`]
          .forEach((value) => row.append(node("td", "", String(value))));
        body.append(row);
      });
    } catch (error) {
      body.replaceChildren();
      const row = node("tr");
      const cell = node("td", "error-state", error.message);
      cell.colSpan = 4;
      row.append(cell);
      body.append(row);
    }
  }

  async function initAdmin() {
    const metrics = document.getElementById("adminMetrics");
    const rows = document.getElementById("adminStudents");
    const load = async () => {
      const data = await api("/api/admin/dashboard");
      metrics.replaceChildren();
      [
        ["Students", data.total_students],
        ["Jobs", data.total_jobs],
        ["Applications", data.total_applications]
      ].forEach(([label, value]) => {
        const card = node("article", "admin-metric");
        card.append(node("span", "stat-label", label), node("strong", "", String(value)));
        metrics.append(card);
      });
      rows.replaceChildren();
      if (!data.students.length) {
        const row = node("tr");
        const cell = node("td", "", "No student accounts found.");
        cell.colSpan = 4;
        row.append(cell);
        rows.append(row);
        return;
      }
      data.students.forEach((student) => {
        const row = node("tr");
        row.append(node("td", "", `${student.full_name}\n${student.email}`));
        row.append(node("td", "", `${student.education || "—"}\n${student.college || ""}`));
        row.append(node("td", "", `${student.test_marks}%`));
        row.append(node("td", "", `${student.resume_score}%`));
        rows.append(row);
      });
    };
    try {
      await load();
    } catch (error) {
      metrics.replaceChildren(node("p", "error-state", error.message));
      rows.replaceChildren();
    }
  }

  const initializers = {
    "resume-builder": initResumeBuilder,
    "resume-score": initResumeScore,
    "mock-interview": initMockInterview,
    "mock-tests": initMockTests,
    experiences: initExperiences,
    projects: initProjects,
    roadmap: initRoadmap,
    "skill-gap": initSkillGap,
    leaderboard: initLeaderboard,
    admin: initAdmin
  };
  if (initializers[tool]) initializers[tool]();
})();
