FROM python:3.11-slim
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev && rm -rf /var/lib/apt/lists/*
WORKDIR /runner
COPY runner.py /runner/runner.py
ENTRYPOINT ["python3", "-I", "/runner/runner.py"]
