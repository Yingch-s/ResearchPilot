"""Run protocol tests in a disposable PostgreSQL database."""
import os
from pathlib import Path
import shutil
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
BACKEND = ROOT / "backend" if (ROOT / "backend/pom.xml").exists() else ROOT
SUITES = (
    "RpAdmissionServiceIT", "ChaosWorkerDeathIT", "BoundedWorkerOrchestratorTest",
    "RpEventLoggerConcurrencyTest", "RpClaimVerifierLayer1Test", "ContextCompactorTest",
    "EmbeddingBatchCheckpointTest", "ResearchExecutionIT", "ResearchParentPromptTest", "QuickParentPromptTest",
)


def main():
    maven = shutil.which("mvn")
    if not maven:
        raise SystemExit("Maven is required on PATH")
    name = "researchpilot-test-" + uuid.uuid4().hex[:12]
    db = "researchpilot"
    subprocess.run(["docker", "run", "--rm", "-d", "--name", name, "-p", "127.0.0.1::5432",
                    "-e", f"POSTGRES_USER={db}", "-e", f"POSTGRES_PASSWORD={db}",
                    "-e", f"POSTGRES_DB={db}", "pgvector/pgvector:pg16"], check=True)
    try:
        for _ in range(90):
            if subprocess.run(["docker", "exec", name, "pg_isready", "-h", "127.0.0.1", "-U", db],
                              stdout=subprocess.DEVNULL).returncode == 0:
                break
            time.sleep(1)
        else:
            raise RuntimeError("PostgreSQL did not become ready")
        with (BACKEND / "src/main/resources/rp_schema.sql").open("rb") as schema:
            subprocess.run(["docker", "exec", "-i", name, "psql", "-q", "-v", "ON_ERROR_STOP=1",
                            "-U", db, "-d", db], stdin=schema, check=True)
        port = subprocess.check_output(["docker", "port", name, "5432/tcp"], text=True).strip().split(":")[-1]
        env = dict(os.environ, RP_TEST_DB_URL=f"jdbc:postgresql://127.0.0.1:{port}/{db}")
        subprocess.run([maven, "-Drp.skipTests=false", "-Dtest=" + ",".join(SUITES), "test"],
                       cwd=BACKEND, env=env, check=True)
        count = 0
        for suite in SUITES:
            reports = list((BACKEND / "target/surefire-reports").glob(f"TEST-*.{suite}.xml"))
            if len(reports) != 1:
                raise RuntimeError(f"Missing test report: {suite}")
            result = ET.parse(reports[0]).getroot()
            if int(result.get("tests", 0)) < 1 or any(int(result.get(k, 0)) for k in ("failures", "errors", "skipped")):
                raise RuntimeError(f"Incomplete suite: {suite}")
            count += int(result.get("tests"))
        print(f"Verified {count} protocol tests in {len(SUITES)} suites.")
    finally:
        subprocess.run(["docker", "rm", "-f", name], check=True)


if __name__ == "__main__":
    main()
