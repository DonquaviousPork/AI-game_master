# Stage 3 deployment log

## 2026-12-18

- Verified `course-demo/my-agent.jar` is present (35,685,131 bytes).
- Verified `EvalSession` applies a 90-second deadline to each input and the
  evaluation session tests cover deadline handling.
- Verified the README contains an Evaluation section with the evaluation-session
  invocation and course workflow.
- Ran `mvn test`: 394 tests passed; 0 failures, 0 errors, 0 skipped.
- Docker image build and preflight were not run.

The jar was already present when checked; this log does not claim it was recopied
during this session. Docker remains the next deployment check when requested.
