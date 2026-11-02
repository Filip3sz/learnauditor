<p>
  <b>DEMO</b>
  <a href="https://filip3sz.github.io/learnauditor/learnauditor.html">filip3sz.github.io/learnauditor/learnauditor.html ↗</a>
</p>
<p>
  The full source code is private. Selected implementation details and code snippets are available in the <a href="#architecture--technical-solutions"><b>Architecture & Technical Solutions</b></a> section below.
</p>

<h1>LEARNAUDITOR - AI-ASSISTED EXAM PLATFORM</h1>
<p>
  <b>LearnAuditor</b> is an AI-assisted examination platform built with Java 21, Spring Boot 3.3.0, and Spring AI (1.0.0-M1). It automates the evaluation of open-ended written answers, multi-page handwritten stylus sheets, and containerized programming tasks using locally hosted Qwen 3.5 models (<code>qwen3.5:9b</code>, <code>qwen3.5:4b</code>, <code>qwen3.5:2b</code>) via Ollama. The platform supports single-agent grading with multimodal sheet transcription as well as multi-agent grading combining three independent evaluations through median scoring and majority authorship voting. PostgreSQL 16 provides persistent storage for exams, drafts, jury votes, and results, while Redis 7 manages OTP verification, JWT sessions, and DocsHelper exam draft imports.
</p>

<h2>System Capabilities</h2>
<p>
  <b>Passwordless Instructor Access & Plans:</b> Instructors sign in with a one-time email OTP code or optional Google OAuth2. Accounts support <code>Standard</code>, <code>Plus</code>, and <code>Premium</code> plans with weekly exam quotas and feature tiers.<br>
  <b>Instructor Dashboard, Multi-Mode Tasks & DocsHelper Import:</b> Create, edit, search, and reorder written, multi-page stylus sheet, or containerized programming tasks (with I/O test cases and HTML/CSS preview), or import ready-made exam drafts from DocsHelper.<br>
  <b>Student Exam View, Autosave & Countdown:</b> Join with a six-character code, nickname with avatar, and optional password. Supports live draft autosave, a 10-minute session resume window, single-tab lock, and optional countdown timers that auto-submit saved drafts.<br>
  <b>Single & Multi-Agent Qwen 3.5 Grading:</b> Evaluates text, handwritten sheets (transcribed via <code>qwen3.5:9b</code> vision), or code verdicts (0–100% plus feedback) via <code>qwen3.5:9b</code> (Tobi), or combines three Qwen 3.5 jurors (<code>qwen3.5:9b</code>, <code>qwen3.5:4b</code>, <code>qwen3.5:2b</code>) using the median score.<br>
  <b>Authorship & Vibe-Coding Flags:</b> Flags AI-like patterns in written answers (requiring at least 2 of 3 votes in multi-agent mode, with paste and focus-loss counts as context), assigning a provisional 0% until reviewed; skipped in AI-only mode.<br>
  <b>Results, 1-Click Review & Final Report Card:</b> Instructors approve suggested AI/test scores in one click or override grades with automatic recalculation and per-task statistics; students receive Tobi's AI summary and a 30-day private result report card.
</p>

<h2>Tech Stack</h2>
<p>
  <b>Language & Framework:</b> Java 21, Spring Boot 3.3.0, Spring MVC, and Spring Data JPA<br>
  <b>AI Integration:</b> Spring AI 1.0.0-M1 (<code>ChatClient</code>, multimodal <code>Media</code>, and serialized <code>OllamaApi</code> with <code>think: false</code>)<br>
  <b>Local Model Runtime:</b> Ollama with Qwen 3.5 — <code>qwen3.5:2b</code> (Tobi), <code>qwen3.5:4b</code> (Bobi), and <code>qwen3.5:9b</code> (Lobi). Each juror transcribes its own copy of the handwritten pages and assesses that transcription.<br>
  <b>Code Execution Sandbox:</b> Isolated Docker containers (<code>eclipse-temurin:21-jdk</code>, <code>node:22</code>, <code>php:8.4</code>, <code>gcc:14</code>, <code>mono:6.12</code>) for compilation, syntax checks, and automated I/O test cases, plus HTML/CSS preview<br>
  <b>Web Interface:</b> Server-rendered Thymeleaf templates, responsive Aurora Interface CSS, interactive canvas sheet workspace, and JavaScript<br>
  <b>Authentication:</b> Spring Security, stateless JWT cookies (JJWT 0.13.0), Spring Mail one-time OTP codes via SMTP, and optional Google OAuth2 / OIDC sign-in<br>
  <b>Data Storage:</b> PostgreSQL 16 stores accounts, plans, exams, drafts, attempts, JSONB jury votes, and answers. Redis 7 stores OTP codes, active JWTs, and temporary DocsHelper exam drafts.<br>
  <b>Data Exchange:</b> REST endpoints, centralized JSON error handling, and Jackson mapping<br>
  <b>Build & Local Services:</b> Maven, Lombok, Docker Compose, and Testcontainers
</p>

<h2>Architecture & Technical Solutions</h2>
<p>
  <b>1. Exam, Plan, and Attempt Model</b><br>
  Spring Data JPA maps accounts, plans, exams, options, and ordered tasks (supporting written text, multi-page handwritten sheets, or programming tasks) to PostgreSQL with pessimistic locking for quota checks and concurrent edits. <code>UserTest</code> stores student attempts, saved drafts, deadlines, and final scores, while <code>ExamDeadlineScheduler</code> automatically finalizes expired timed attempts and <code>AccountService</code> expires paid plans on a schedule.
</p>
<details>
  <summary>View code · Closing an expired attempt</summary>
  <p><code>UserTestService.java</code></p>
  <p>After locking the row, the service checks the deadline and completion status again. If the student has already submitted the exam, the scheduler skips it.</p>
<pre><code>@Transactional
public void finishExpiredAttempt(UUID attemptId) {
    userTestRepository.findAttemptForUpdate(attemptId)
            .filter(attempt -&gt; attempt.getCompletedAt() == null &amp;&amp; attempt.deadlineReached(Instant.now()))
            .ifPresent(this::finishExpiredAttempt);
}</code></pre>
</details>
<p>
  <b>2. Spring MVC, Stateless Auth (OTP & Google OAuth2), and DocsHelper Bridge</b><br>
  Thymeleaf renders the landing page, sign-in view, instructor dashboard, and student portal protected by CSRF and stateless JWT cookies validated against Redis (with Lua scripts verifying OTP attempts and optional Google OAuth2 sign-in issuing the same session cookie). <code>DocshelperService</code> stores incoming exam drafts from DocsHelper in Redis and imports them onto the instructor's account immediately or right after sign-in via a short-lived cookie.
</p>
<details>
  <summary>View code · Verifying a one-time code in Redis</summary>
  <p><code>AuthService.java</code></p>
  <p>The Lua script checks and consumes a valid code in one atomic operation. A failed attempt increments the counter without extending the code’s lifetime.</p>
<pre><code>private static final RedisScript&lt;Long&gt; VERIFY_CODE = RedisScript.of("""
        local value = redis.call('GET', KEYS[1])
        if not value then return 0 end
        local purpose, code, attempts = value:match('^(%a+):(%d+):(%d+)$')
        if not purpose or tonumber(attempts) &gt;= 5 then return 0 end
        if code == ARGV[1] then
            redis.call('DEL', KEYS[1])
            return 1
        end
        redis.call('SET', KEYS[1], purpose .. ':' .. code .. ':' .. (tonumber(attempts) + 1), 'KEEPTTL')
        return 0
        """, Long.class);</code></pre>
</details>
<p>
  <b>3. Multimodal & Multi-Agent Qwen 3.5 Grading and Reporting</b><br>
  <code>OllamaConfig</code> serializes requests and disables thinking. For handwritten answers, each juror transcribes the PNG pages and grades its own transcription before the next juror starts. Tobi handles single-agent grading and exam summaries. Multi-agent grading records the jury votes and uses the median and majority review flag.
</p>
<details>
  <summary>View code · Combining three Qwen 3.5 scores and review votes</summary>
  <p><code>AiEvaluatorService.java</code></p>
  <p>The middle juror in the sorted score order determines both the grade and its feedback. At least two of the three jurors must flag the answer for review.</p>
<pre><code>List&lt;AiEvaluationResponse&gt; evaluations = List.of(primary, second, third);
List&lt;Integer&gt; scores = evaluations.stream().map(AiEvaluationResponse::scorePercentage).toList();
List&lt;Integer&gt; order = List.of(0, 1, 2).stream().sorted(Comparator.comparingInt(scores::get)).toList();
AiEvaluationResponse median = evaluations.get(order.get(1));
List&lt;AiEvaluationResponse&gt; flagged = evaluations.stream().filter(AiEvaluationResponse::isVibeCoded).toList();
List&lt;Boolean&gt; flags = evaluations.stream().map(AiEvaluationResponse::isVibeCoded).toList();
boolean needsVerification = flagged.size() &gt;= 2;
String vibeCodedFeedback = needsVerification ? flagged.stream()
        .map(AiEvaluationResponse::vibeCodedFeedback)
        .filter(Objects::nonNull)
        .distinct()
        .collect(Collectors.joining("\n")) : null;
return new AiEvaluationResponse(median.scorePercentage(), median.feedback(), needsVerification,
        vibeCodedFeedback, new AiEvaluationResponse.Jury(scores, order, flags, null));</code></pre>
</details>
<p>
  <b>4. Submission Locks and Isolated Docker Code Execution</b><br>
  Tasks use sequential numbers within each exam (<code>/api/user/tasks/{id}/task/{taskNumber}/submit</code>). Signed JWT cookies bind a browser to an active attempt, Web Locks prevent opening the same attempt in multiple tabs, and database row locks prevent duplicate task submissions. In programming mode, <code>JavaCompilationService</code> compiles and executes student code against I/O test cases inside resource-limited Docker containers and immediately records 0% on build failure without invoking Ollama.
</p>
<details>
  <summary>View code · Handling a duplicate submission</summary>
  <p><code>UserTaskService.java</code></p>
  <p>After locking the attempt, the service looks for an existing answer. If it finds one, it returns the original submission ID and skips the second write.</p>

<pre><code>String studentName = request.name().trim();
UserTest currentProgress = userTestRepository.findForUpdate(testId, studentName)
        .orElseThrow(() -&gt; new IllegalArgumentException(
                "Nie znaleziono podejścia do egzaminu. Wykonaj check-in."));

currentProgress.requireAttemptId(request.attemptId());
currentProgress.requireResumeWindow(Instant.now());
Task task = taskRepository.findByTestIdAndTaskNumber(testId, taskNumber)
        .orElseThrow(() -&gt; new IllegalArgumentException(
                "Zadanie o podanym numerze nie istnieje w tym teście."));

var submitted = userTaskRepository.findFirstByTaskIdAndUserNameIgnoreCaseOrderBySubmittedAtAsc(
        task.getId(), studentName);
if (submitted.isPresent()) {
    return submitted.get().getId();
}</code></pre>
</details>

<h2>Installation & Configuration</h2>
<p>
  <b>1. Prerequisites</b><br>
  Ensure you have <b>JDK 21</b>, <b>Maven 3.x</b>, <b>Ollama</b>, and <b>Docker Desktop</b> installed on your environment.
</p>
<p>
  <b>2. Setup Local Model via Ollama</b><br>
  Pull the required LLM chat in your terminal:
</p>
<pre><code>ollama pull qwen3.5:9b
ollama pull qwen3.5:4b
ollama pull qwen3.5:2b
launchctl setenv OLLAMA_NUM_PARALLEL 1
launchctl setenv OLLAMA_MAX_LOADED_MODELS 3
launchctl setenv OLLAMA_FLASH_ATTENTION 1
launchctl setenv OLLAMA_KV_CACHE_TYPE q8_0</code></pre>
<p>
  <b>3. Start PostgreSQL & Redis via Docker</b><br>
  Before run the PostgreSQL and Redis containers set <code>POSTGRES_USER</code> and <code>POSTGRES_PASSWORD</code> in your shell or local <code>.env</code> file before starting Docker.
  For an existing database volume, use the credentials already configured in PostgreSQL.
</p>
<pre><code>docker compose up -d</code></pre>
<p>
  <b>4. Run the Application</b><br>
  Provide <code>POSTGRES_USER</code> and <code>POSTGRES_PASSWORD</code> in the local <code>.env</code> file or as environment variables for Spring Boot. Then Build and start the Spring Boot backend using Maven:
</p>
<pre><code>mvn clean spring-boot:run</code></pre>
<p>
  Once started, navigate to <code>http://localhost:8080</code> in your browser to access the LearnAuditor dashboard. The student platform will be available at <code>/exam</code>.
</p>

<hr>

<p>
  <b>DEMO</b>
  <a href="https://filip3sz.github.io/learnauditor/learnauditor.html">filip3sz.github.io/learnauditor/learnauditor.html ↗</a>
</p>
<p>
  Pełny kod źródłowy jest prywatny. Wybrane fragmenty kodu i szczegóły implementacji znajdziesz poniżej w sekcji <a href="#architektura-i-rozwiązania-techniczne"><b>Architektura i Rozwiązania Techniczne</b></a>.
</p>

<h1>LEARNAUDITOR - PLATFORMA EGZAMINACYJNA WSPOMAGANA PRZEZ AI</h1>
<p>
  <b>LearnAuditor</b> to platforma egzaminacyjna wspomagana przez AI, zbudowana w oparciu o Javę 21, Spring Boot 3.3.0 oraz Spring AI (1.0.0-M1). Automatyzuje ocenę odpowiedzi pisemnych, wielostronicowych odręcznych kartek pod rysik oraz konteneryzowanych zadań programistycznych przy użyciu lokalnych modeli z rodziny Qwen 3.5 (<code>qwen3.5:9b</code>, <code>qwen3.5:4b</code>, <code>qwen3.5:2b</code>) uruchamianych w Ollamie. System obsługuje ocenę jednoagentową z wizyjnym odczytem kartek oraz tryb wieloagentowy łączący trzy niezależne oceny za pomocą mediany punktów i głosowania większościowego. PostgreSQL 16 odpowiada za trwały zapis egzaminów, szkiców, głosów jury i wyników, natomiast Redis 7 obsługuje kody OTP, sesje JWT oraz import szkiców z DocsHelpera.
</p>

<h2>Możliwości Systemu</h2>
<p>
  <b>Dostęp bez hasła i plany kont:</b> Logowanie jednorazowym kodem e-mail OTP lub opcjonalnie przez Google OAuth2. Konta obsługują plany <code>Standard</code>, <code>Plus</code> i <code>Premium</code> z tygodniowymi limitami testów oraz dostępem do rozszerzonych opcji.<br>
  <b>Panel prowadzącego, tryby zadań i import z DocsHelpera:</b> Tworzenie, edycja, wyszukiwanie i zmiana kolejności zadań pisemnych, na wielostronicowej kartce pod rysik lub programistycznych w Dockerze (z testami I/O i podglądem HTML/CSS) oraz import szkiców egzaminów z DocsHelpera.<br>
  <b>Widok ucznia, autozapis i limit czasu:</b> Dołączanie sześcioznakowym kodem i nickiem z awatarem (opcjonalnie z hasłem), automatyczny zapis szkiców, 10-minutowe okno wznowienia sesji, blokada wielu kart oraz odliczanie czasu z automatycznym oddaniem szkiców.<br>
  <b>Ocena pojedyncza i wieloagentowa Qwen 3.5:</b> Ocena tekstu, odręcznych kartek (odczytywanych wizyjnie przez <code>qwen3.5:9b</code>) lub werdyktów testów kodu (0–100% i komentarz) przez <code>qwen3.5:9b</code> (Tobi) albo w trybie wieloagentowym przez trzech jurorów Qwen 3.5 (<code>qwen3.5:9b</code>, <code>qwen3.5:4b</code>, <code>qwen3.5:2b</code>) z medianą wyniku.<br>
  <b>Oznaczanie odpowiedzi do weryfikacji:</b> Heurystyka wykrywa sygnały użycia AI w odpowiedziach (w trybie wieloagentowym wymagane co najmniej 2 z 3 głosów, z liczbą wklejeń i utrat fokusu jako kontekstem) i nadaje tymczasowe 0% do czasu decyzji prowadzącego; wyłączana w trybie „Tylko AI”.<br>
  <b>Wyniki, szybka akceptacja i karta raportu końcowego:</b> Prowadzący może jednym kliknięciem zatwierdzić sugerowany wynik AI/testów lub ręcznie skorygować punkty z przeliczeniem średniej i statystyk, a uczeń otrzymuje podsumowanie Tobiego i 30-dniowy prywatny link do karty raportu.
</p>

<h2>Stos Technologiczny</h2>
<p>
  <b>Język i framework:</b> Java 21, Spring Boot 3.3.0, Spring MVC i Spring Data JPA<br>
  <b>Integracja z AI:</b> Spring AI 1.0.0-M1 (<code>ChatClient</code>, multimodalne <code>Media</code> oraz kolejkowane <code>OllamaApi</code> z wymuszonym <code>think: false</code>)<br>
  <b>Lokalne uruchamianie modeli:</b> Ollama z Qwen 3.5 — <code>qwen3.5:2b</code> (Tobi), <code>qwen3.5:4b</code> (Bobi) i <code>qwen3.5:9b</code> (Lobi). Każdy juror sam odczytuje kartkę i ocenia swój odczyt.<br>
  <b>Środowisko wykonywania kodu:</b> Odizolowane kontenery Docker (<code>eclipse-temurin:21-jdk</code>, <code>node:22</code>, <code>php:8.4</code>, <code>gcc:14</code>, <code>mono:6.12</code>) do kompilacji, kontroli składni i testów I/O oraz podgląd HTML/CSS<br>
  <b>Interfejs webowy:</b> Szablony Thymeleaf renderowane po stronie serwera, responsywny motyw Aurora Interface w CSS, interaktywna kartka canvas i JavaScript<br>
  <b>Uwierzytelnianie:</b> Spring Security, bezstanowe ciasteczka JWT (JJWT 0.13.0), jednorazowe kody e-mail OTP przez Spring Mail oraz opcjonalne logowanie Google OAuth2 / OIDC<br>
  <b>Przechowywanie danych:</b> PostgreSQL 16 przechowuje konta, plany, egzaminy, szkice, podejścia, głosy jury (JSONB) i odpowiedzi. Redis 7 przechowuje kody OTP, aktywne tokeny JWT i tymczasowe szkice z DocsHelpera.<br>
  <b>Wymiana danych:</b> Endpointy REST, centralna obsługa błędów JSON i mapowanie Jacksonem<br>
  <b>Budowanie i usługi lokalne:</b> Maven, Lombok, Docker Compose i Testcontainers
</p>

<h2>Architektura i Rozwiązania Techniczne</h2>
<p>
  <b>1. Model egzaminu, planów i podejść</b><br>
  Spring Data JPA mapuje konta, plany, egzaminy, opcje i uporządkowane zadania (tekstowe, na wielostronicowej kartce lub programistyczne) w PostgreSQL z blokadami pesymistycznymi przy limitach i edycji. <code>UserTest</code> zapisuje podejścia uczniów, szkice odpowiedzi, terminy zakończenia i wyniki, <code>ExamDeadlineScheduler</code> automatycznie zamyka przeterminowane podejścia, a <code>AccountService</code> cyklicznie wygasza zakończone plany płatne.
</p>
<details>
  <summary>Zobacz kod · Zamknięcie podejścia po upływie czasu</summary>
  <p><code>UserTestService.java</code></p>
  <p>Po uzyskaniu blokady wiersza serwis ponownie sprawdza termin i stan podejścia. Jeśli uczeń już oddał pracę, harmonogram pomija to podejście.</p>
<pre><code>@Transactional
public void finishExpiredAttempt(UUID attemptId) {
    userTestRepository.findAttemptForUpdate(attemptId)
            .filter(attempt -&gt; attempt.getCompletedAt() == null &amp;&amp; attempt.deadlineReached(Instant.now()))
            .ifPresent(this::finishExpiredAttempt);
}</code></pre>
</details>
<p>
  <b>2. Widoki MVC, bezstanowe uwierzytelnianie (OTP i Google OAuth2) oraz most z DocsHelperem</b><br>
  Thymeleaf renderuje stronę główną, logowanie, panel prowadzącego i portal ucznia chronione przez CSRF i bezstanowe ciasteczka JWT weryfikowane w Redisie (z atomowymi skryptami Lua dla OTP oraz opcjonalnym logowaniem Google OAuth2 wystawiającym tę samą sesję). <code>DocshelperService</code> przyjmuje szkice egzaminów z DocsHelpera do Redisa i tworzy z nich testy od razu lub automatycznie po zalogowaniu dzięki krótkotrwałemu ciasteczku.
</p>
<details>
  <summary>Zobacz kod · Jednorazowa weryfikacja kodu OTP w Redisie</summary>
  <p><code>AuthService.java</code></p>
  <p>Skrypt Lua sprawdza kod i usuwa go po poprawnej weryfikacji w jednej operacji. Po błędnej próbie zwiększa licznik bez przedłużania ważności kodu.</p>
<pre><code>private static final RedisScript&lt;Long&gt; VERIFY_CODE = RedisScript.of("""
        local value = redis.call('GET', KEYS[1])
        if not value then return 0 end
        local purpose, code, attempts = value:match('^(%a+):(%d+):(%d+)$')
        if not purpose or tonumber(attempts) &gt;= 5 then return 0 end
        if code == ARGV[1] then
            redis.call('DEL', KEYS[1])
            return 1
        end
        redis.call('SET', KEYS[1], purpose .. ':' .. code .. ':' .. (tonumber(attempts) + 1), 'KEEPTTL')
        return 0
        """, Long.class);</code></pre>
</details>
<p>
  <b>3. Multimodalna i wieloagentowa ocena Qwen 3.5 oraz raport końcowy</b><br>
  <code>OllamaConfig</code> wykonuje po jednym żądaniu naraz i wyłącza myślenie. Przy zadaniu na kartce każdy juror odczytuje strony PNG i ocenia własny odczyt przed uruchomieniem kolejnego jurora. Tobi ocenia w trybie jednoagentowym i podsumowuje egzamin. Tryb wieloagentowy zapisuje głosy, wylicza medianę i ustala flagę weryfikacji większością.
</p>
<details>
  <summary>Zobacz kod · Mediana trzech ocen Qwen 3.5 i głosowanie nad weryfikacją</summary>
  <p><code>AiEvaluatorService.java</code></p>
  <p>Punkty i komentarz pochodzą od jurora zajmującego środkową pozycję po posortowaniu wyników. O skierowaniu odpowiedzi do weryfikacji decydują co najmniej dwa głosy z trzech.</p>
<pre><code>List&lt;AiEvaluationResponse&gt; evaluations = List.of(primary, second, third);
List&lt;Integer&gt; scores = evaluations.stream().map(AiEvaluationResponse::scorePercentage).toList();
List&lt;Integer&gt; order = List.of(0, 1, 2).stream().sorted(Comparator.comparingInt(scores::get)).toList();
AiEvaluationResponse median = evaluations.get(order.get(1));
List&lt;AiEvaluationResponse&gt; flagged = evaluations.stream().filter(AiEvaluationResponse::isVibeCoded).toList();
List&lt;Boolean&gt; flags = evaluations.stream().map(AiEvaluationResponse::isVibeCoded).toList();
boolean needsVerification = flagged.size() &gt;= 2;
String vibeCodedFeedback = needsVerification ? flagged.stream()
        .map(AiEvaluationResponse::vibeCodedFeedback)
        .filter(Objects::nonNull)
        .distinct()
        .collect(Collectors.joining("\n")) : null;
return new AiEvaluationResponse(median.scorePercentage(), median.feedback(), needsVerification,
        vibeCodedFeedback, new AiEvaluationResponse.Jury(scores, order, flags, null));</code></pre>
</details>
<p>
  <b>4. Kontrola zgłoszeń i izolowane wykonywanie kodu w Dockerze</b><br>
  Zadania mają lokalną numerację w obrębie egzaminu (<code>/api/user/tasks/{id}/task/{taskNumber}/submit</code>). Podpisane ciasteczka JWT wiążą przeglądarkę z podejściem, Web Locks blokuje otwarcie tego samego podejścia w wielu kartach, a blokada wiersza w bazie zapobiega duplikatom zgłoszeń. W trybie programistycznym <code>JavaCompilationService</code> kompiluje i testuje kod na przypadkach I/O w kontenerach Docker z limitami czasu i pamięci, przy błędzie kompilacji od razu zapisując 0% bez wywoływania Ollamy.
</p>
<details>
  <summary>Zobacz kod · Obsługa ponownego wysłania odpowiedzi</summary>
  <p><code>UserTaskService.java</code></p>
  <p>Po zablokowaniu podejścia serwis sprawdza, czy odpowiedź już istnieje. Jeśli tak, zwraca jej identyfikator i pomija ponowny zapis.</p>

<pre><code>String studentName = request.name().trim();
UserTest currentProgress = userTestRepository.findForUpdate(testId, studentName)
        .orElseThrow(() -&gt; new IllegalArgumentException(
                "Nie znaleziono podejścia do egzaminu. Wykonaj check-in."));

currentProgress.requireAttemptId(request.attemptId());
currentProgress.requireResumeWindow(Instant.now());
Task task = taskRepository.findByTestIdAndTaskNumber(testId, taskNumber)
        .orElseThrow(() -&gt; new IllegalArgumentException(
                "Zadanie o podanym numerze nie istnieje w tym teście."));

var submitted = userTaskRepository.findFirstByTaskIdAndUserNameIgnoreCaseOrderBySubmittedAtAsc(
        task.getId(), studentName);
if (submitted.isPresent()) {
    return submitted.get().getId();
}</code></pre>
</details>

<h2>Instalacja i Konfiguracja</h2>
<p>
  <b>1. Wymagania Wstępne</b><br>
  Upewnij się, że w Twoim środowisku deweloperskim zainstalowane są: <b>JDK 21</b>, <b>Maven</b>, silnik <b>Ollama</b> oraz <b>Docker Desktop</b>.
</p>
<p>
  <b>2. Pobranie Lokalnego Modelu Lokalnego w Ollama</b><br>
  Pobierz wymagany model dla czatu:
</p>
<pre><code>ollama pull qwen3.5:9b
ollama pull qwen3.5:4b
ollama pull qwen3.5:2b
launchctl setenv OLLAMA_NUM_PARALLEL 1
launchctl setenv OLLAMA_MAX_LOADED_MODELS 3
launchctl setenv OLLAMA_FLASH_ATTENTION 1
launchctl setenv OLLAMA_KV_CACHE_TYPE q8_0</code></pre>
<p>
  <b>3. Uruchomienie PostgreSQL i Redisa w Dockerze</b><br>
  Zanim uruchomisz kontenery PostgreSQL i Redis ustaw <code>POSTGRES_USER</code> oraz <code>POSTGRES_PASSWORD</code> w terminalu lub lokalnym pliku <code>.env</code>.
  Przy istniejącym wolumenie użyj danych konta skonfigurowanego już w PostgreSQL.
</p>
<pre><code>docker compose up -d</code></pre>
<p>
  <b>4. Uruchomienie Aplikacji</b><br>
  Ustaw <code>POSTGRES_USER</code> i <code>POSTGRES_PASSWORD</code> w lokalnym pliku <code>.env</code> lub w środowisku aplikacji. Następnie skompiluj i uruchom aplikację Spring Boot przy użyciu Mavena:
</p>
<pre><code>mvn clean spring-boot:run</code></pre>
<p>
  Po pomyślnym uruchomieniu przejdź pod adres <code>http://localhost:8080/dashboard</code> w przeglądarce, aby otworzyć panel aplikacji LearnAuditor. Platforma ucznia znajduje się pod <code>/exam</code>.
</p>