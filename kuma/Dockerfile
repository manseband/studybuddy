FROM eclipse-temurin:25-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends python3-venv \
    && rm -rf /var/lib/apt/lists/*
RUN python3 -m venv /opt/runner
ENV PATH="/opt/runner/bin:${PATH}"
WORKDIR /lesson
RUN python -m pip install --no-cache-dir "kuma-defuzex[otlp]==0.3.10"
COPY evaluate.py preflight.py java_session.py local_model.py ./
COPY requirement.md my-agent.jar /workspace/
# StudyBuddy: every Case starts from this prepared database (see requirement.md). It lives outside
# /workspace so that the Agent's database writes are not reported as changes to the evaluated files.
COPY seed/studybuddy.db /opt/studybuddy/studybuddy.db
ENV STUDYBUDDY_DB_PATH=/opt/studybuddy/studybuddy.db
ENV OTEL_TRACES_EXPORTER=otlp OTEL_METRICS_EXPORTER=none OTEL_LOGS_EXPORTER=none
ENV PYTHONUNBUFFERED=1
CMD ["python", "evaluate.py"]
