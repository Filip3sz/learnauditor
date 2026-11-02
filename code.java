import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Standalone Java 21 examples from the LearnAuditor README. */
public final class code {
    private final AttemptRepository userTestRepository;
    private final TaskRepository taskRepository;
    private final SubmissionRepository userTaskRepository;
    private final Consumer<UserTest> completeAttempt;

    public code(AttemptRepository userTestRepository, TaskRepository taskRepository,
                  SubmissionRepository userTaskRepository, Consumer<UserTest> completeAttempt) {
        this.userTestRepository = userTestRepository;
        this.taskRepository = taskRepository;
        this.userTaskRepository = userTaskRepository;
        this.completeAttempt = completeAttempt;
    }

    // In LearnAuditor, Spring opens a transaction and the repository locks the attempt row.
    public void finishExpiredAttempt(UUID attemptId) {
        userTestRepository.findAttemptForUpdate(attemptId)
                .filter(attempt -> attempt.getCompletedAt() == null && attempt.deadlineReached(Instant.now()))
                .ifPresent(completeAttempt);
    }

    // Lua source used by Spring Data Redis in the application.
    public static final String VERIFY_CODE = """
            local value = redis.call('GET', KEYS[1])
            if not value then return 0 end
            local purpose, code, attempts = value:match('^(%a+):(%d+):(%d+)$')
            if not purpose or tonumber(attempts) >= 5 then return 0 end
            if code == ARGV[1] then
                redis.call('DEL', KEYS[1])
                return 1
            end
            redis.call('SET', KEYS[1], purpose .. ':' .. code .. ':' .. (tonumber(attempts) + 1), 'KEEPTTL')
            return 0
            """;

    public static AiEvaluationResponse combine(AiEvaluationResponse primary,
                                               AiEvaluationResponse second,
                                               AiEvaluationResponse third) {
        List<AiEvaluationResponse> evaluations = List.of(primary, second, third);
        AiEvaluationResponse median = evaluations.stream()
                .sorted(Comparator.comparingInt(AiEvaluationResponse::scorePercentage))
                .toList()
                .get(1);
        List<AiEvaluationResponse> flagged = evaluations.stream().filter(AiEvaluationResponse::isVibeCoded).toList();
        boolean needsVerification = flagged.size() >= 2;
        String vibeCodedFeedback = needsVerification ? flagged.stream()
                .map(AiEvaluationResponse::vibeCodedFeedback)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.joining("\n")) : null;
        return new AiEvaluationResponse(median.scorePercentage(), median.feedback(), needsVerification, vibeCodedFeedback);
    }

    // Returns the existing submission ID. A new submission is saved by the application.
    public UUID findOriginalSubmission(UUID testId, int taskNumber, SolutionRequest request) {
        String studentName = request.name().trim();
        UserTest currentProgress = userTestRepository.findForUpdate(testId, studentName)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Nie znaleziono podejścia do egzaminu. Wykonaj check-in."));

        currentProgress.requireAttemptId(request.attemptId());
        currentProgress.requireResumeWindow(Instant.now());
        Task task = taskRepository.findByTestIdAndTaskNumber(testId, taskNumber)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Zadanie o podanym numerze nie istnieje w tym teście."));

        var submitted = userTaskRepository.findFirstByTaskIdAndUserNameIgnoreCaseOrderBySubmittedAtAsc(
                task.getId(), studentName);
        if (submitted.isPresent()) {
            return submitted.get().getId();
        }
        return null;
    }

    public interface AttemptRepository {
        Optional<UserTest> findAttemptForUpdate(UUID attemptId);
        Optional<UserTest> findForUpdate(UUID testId, String studentName);
    }

    public interface TaskRepository {
        Optional<Task> findByTestIdAndTaskNumber(UUID testId, int taskNumber);
    }

    public interface SubmissionRepository {
        Optional<Submission> findFirstByTaskIdAndUserNameIgnoreCaseOrderBySubmittedAtAsc(
                long taskId, String studentName);
    }

    public interface UserTest {
        Instant getCompletedAt();
        boolean deadlineReached(Instant time);
        void requireAttemptId(UUID attemptId);
        void requireResumeWindow(Instant time);
    }

    public record SolutionRequest(String name, UUID attemptId) {}

    public record Task(long id) {
        public long getId() {
            return id;
        }
    }

    public record Submission(UUID id) {
        public UUID getId() {
            return id;
        }
    }

    public record AiEvaluationResponse(int scorePercentage, String feedback,
                                       boolean isVibeCoded, String vibeCodedFeedback) {}
}
